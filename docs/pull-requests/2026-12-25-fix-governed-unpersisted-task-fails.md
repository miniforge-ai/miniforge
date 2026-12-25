<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): a governed DAG task whose work is not on the remote fails

## Overview

This changes behaviour. A governed DAG task whose run completed while some phase's work never reached the
remote used to report done. It now fails with `:anomalies/dag-task-work-not-pushed`, naming its branch and those
phases. Its dependents do not run, and its branch is not registered for them. This covers a phase whose push
failed and a phase whose commit was held back from the remote, when no later push carried either. A held persist
of a clean worktree now asks the remote whether HEAD is there, so a commit the agent made itself counts as held.

Each boundary persist that pushes now also records the commit it pushed (`:execution/pushed-sha`), and a done task
carries the last one as `:task-commit-sha`.

## Motivation

After each phase, the runner persists the task's workspace (`persist-workspace-at-phase-boundary!`). In governed
mode that commits in the capsule and pushes `task/<environment-id>` to the remote (`workspace/git-persist!`). A
failed push is a warning: `:workflow/persist-rejected`. `track-unpersisted` keeps the phase in
`:execution/unpersisted-phases`, so the next boundary's commit names it. Nothing else reads that set.

So a task whose last push failed still completes. `run-mini-workflow` reports it done with `:task-branch` set,
and `register-batch-branches!` registers that branch for the task's dependents. On the remote the branch is
missing, or holds the work up to the last push that succeeded. A dependent then starts from a base without its
parent's work, and nothing says so.

What a rejected push looks like today:

1. The push exits non-zero: a non-fast-forward, an auth failure, a network failure, or a `--force-with-lease` whose
   lease no longer holds. `git-persist!` returns `:persist-push-failed` with git's stderr.
2. The `ls-remote` that decides whether a held commit is owed fails: `:persist-pending-failed`.
3. An exception: `:persist-failed`, or caught and logged by the boundary, which then returns nil.

The boundary has no retry. The next boundary pushes again. Its `ls-remote` sees that the remote is not at HEAD,
and it pushes the commit the failed boundary made, with any new one. That push clears the set. Release has its own
push of its pull request branch, with one retry over HTTPS with a token (`release-executor/sandbox/push-branch!`),
which is separate from this.

So a failed push at an intermediate boundary stays a warning. A phase still unpersisted when the run completes
means no later push carried its work.

A held commit is the other way work misses the remote. A boundary persist holds its commit (`:push? false`) when a
gate other than `:no-secrets` denied the phase, or when the outgoing-secrets scan could not inspect the worktree
(`:worktree-uninspectable`). `git-persist!` then commits and returns ok `{:persisted? true :pushed? false}`, and
`track-unpersisted` clears the phase as it does for any ok result. The next persist with `:push? true` pushes the
held commit, because the remote is not at HEAD. After the last boundary nothing pushes it: release pushes only its
own pull request branch, never `task/<environment-id>`. A gate-denied last phase does not complete the run, so a
held last boundary in a completed run means the secrets scan could not inspect it. Failing the task there is the
fail-closed result.

So the two ways work misses the remote are tracked as one set, apart from `:execution/unpersisted-phases`, which
names phases in commit messages. Two sets would leave a gap: after a rejected push, a held boundary with nothing new
to commit returned ok `{:no-changes? true}`. That ok clears the unpersisted phase, and nothing was held.

That answer was the second gap. A held persist of a clean worktree did not ask the remote whether HEAD was there,
so it reported no changes whatever HEAD held. From an empty set, a commit the agent made itself, or a branch never
published, was never tracked, and the task reported done without its work on the remote. `git-persist!` now asks
the remote on a held persist of a clean worktree too, and reports HEAD held back when the remote lacks it.

## Changes in Detail

1. `workspace.clj`, `git-persist!`: the `ls-remote` that decides whether a commit is owed runs when the persist
   pushes or the worktree is clean, so a held persist of a clean worktree asks too. When the remote lacks HEAD, the
   result is `{:persisted? true :pushed? false}` with HEAD's commit, as for a held commit, and nothing is committed
   or pushed. When the remote is at HEAD, it is `{:no-changes? true}`, as before. A failed `ls-remote` is
   `:persist-pending-failed`, so the boundary does not read it as nothing to do. A held persist with changes
   commits them and asks nothing, as before. In the capsule, that `ls-remote` resolves the git credential, as a
   pushing persist's does; only a held persist with changes resolves none.
2. `dag_task_execution.clj`:
   1. New `unpushed-work-anomaly`. For a completed run in governed mode with `:execution/unpublished-phases`, it
      returns `{:anomaly/category :anomalies/dag-task-work-not-pushed}` with a catalog message
      (`:dag/task-work-not-pushed`), `:task/branch` and the phases, sorted.
   2. `run-mini-workflow` fails the task with it rather than reporting done. A done task carries
      `:task-commit-sha` from `:execution/pushed-sha`, and `workflow-result->dag-result` passes it on.
   3. `workflow-result->dag-result` already passes any `:anomaly/category` map through as the error's message,
      and keeps it under `:merge/anomaly`. So the new anomaly reaches the DAG's result with no change there.
3. `runner_environment.clj`:
   1. New `track-pushed` sets `:execution/pushed-sha` when a boundary persist pushed a commit. A held commit
      (`:pushed? false`), a clean worktree, a skipped or a failed persist keep the last one.
   2. New `track-unpublished` adds the phase to `:execution/unpublished-phases` when its persist did not push its
      work: it was skipped, failed or threw, or committed and held the commit. Only a persist that pushes clears the
      set, since its push carries every earlier commit. One that finds nothing to commit or push leaves it.
      git-persist! reports no changes only when the remote is already at HEAD, so keeping the set there fails
      closed and loses nothing. `track-unpersisted` is unchanged,
      so a later commit message still names only phases whose work it commits.
4. `runner_phase_step.clj`: `execute-phase` applies `track-unpublished` and `track-pushed` after
   `track-unpersisted`, to the same persist result.
5. The anomaly carries `:execution/unpublished-phases`, and its message names them. The catalog text says the work
   was not pushed and no later push carried it.
6. `checkpoint_store_records.clj`: `:execution/pushed-sha` and `:execution/unpublished-phases` are checkpointed,
   so a resumed task keeps them. `context.clj` documents both keys.

The check sits where a DAG task is judged done, not in the runner. A run's FSM reaches `:completed` inside the
phase step, before that step's boundary persist runs, and a terminal state is not rewritten
(`transition-to-cancelled` keeps one too). A run that is not a DAG task is unchanged; its release phase publishes
its work with its own push.

Local mode is not checked. It keeps work in a bundle, not on a remote, and its persist never pushes. A governed run
cannot skip its environment (`refuse-skipped-environment-conflict!`), so in governed mode a phase stays unpersisted
only when its persist was rejected, threw, or found a secret, and a phase is unpublished for those reasons or a
held commit.

## Testing Plan

1. JVM, `components/workflow`:
   1. `dag_task_execution_test`:
      1. A governed run whose last two pushes failed: the task fails with the anomaly, naming its branch and both
         phases. No branch is registered, and a one-task plan reports it failed.
      2. A push rejected at one boundary and a later one that succeeds: the task is done with the later commit as
         `:task-commit-sha`, and its branch is registered.
      3. A governed run whose last boundary held its commit: the task fails, its unpublished phases are
         `[:release]`, and no branch is registered.
      4. A push rejected at implement, then a last boundary that holds its commit: the task fails, naming both.
      5. A push rejected at implement, then a last boundary held with nothing new to commit, reported as no
         changes, as git-persist! did before this PR: the task fails, naming implement.
      6. A held commit and a later boundary that pushes: done, with the later commit.
      7. Local mode with a held and an unpersisted phase: done, as before.
   2. `runner_environment_persist_test`:
      1. `track-pushed` records a pushed commit, and keeps the last one for a held commit, a clean worktree, a
         rejected and a skipped persist.
      2. `track-unpublished` adds the phase for a held commit, a rejected and a skipped persist, keeps the set
         through a clean worktree, and clears it on a push.
      3. Two `execute-phase` steps, with the phase step and the boundary persist stubbed: a rejected push, then a
         pushed one. The phase is unpersisted and unpublished after the first, both cleared after the second, and
         the commit recorded.
   3. `checkpoint_store_test`: `:execution/pushed-sha` and `:execution/unpublished-phases` survive a checkpoint.
2. JVM, `components/dag-executor`:
   1. `workspace_test`: a held persist of a clean worktree, with a stubbed exec-fn. The remote at another commit or
      without the branch: HEAD held back, with an `ls-remote` and no commit or push. The remote at HEAD: no
      changes. A failed `ls-remote`: `:persist-pending-failed`, with no push. A held persist with changes runs no
      `ls-remote`.
   2. `oci_cli_test`: a held capsule persist resolves no git credential when it has changes to commit, and
      resolves it once when the worktree is clean.
3. Mutants, each run against the two namespaces above:
   1. The final check removed.
   2. The check applied in local mode too.
   3. `track-pushed` not applied in `execute-phase`.
   4. A commit recorded without a push.
   5. `track-unpublished` not applied in `execute-phase`.
   6. The final check reads `:execution/unpersisted-phases` instead.
   7. `track-unpublished` clears the set on a clean worktree.
   8. `track-unpublished` adds nothing for a held commit.
   9. A held persist of a clean worktree asks the remote nothing (the `(and push? …)` condition restored), against
      `workspace_test` and `oci_cli_test`.
   10. A clean worktree reported as no changes whether or not the remote is at HEAD, against `workspace_test`.
4. The workflow namespaces whose tests run a phase step, a boundary persist or a DAG task. Results are under Results
   below.
5. stratum-lint check, then `--fix` on a copy: no finding, and `--fix` changes nothing. clj-kondo: no error or
   warning.

### Results

1. `dag_task_execution_test`, `runner_environment_persist_test`, `checkpoint_store_test`,
   `runner_iteration_control_test`, `runner_extended_test`, `runner_environment_test`,
   `environment_notifications_test`, `stop_signal_test`, `dag_orchestrator_test`, `dag_resilience_failover_test`,
   `dag_finalize_test` and `runner_test`: 180 tests, 533 assertions, no failure.
2. The new tests take 0.1 ms to 0.2 ms each, warm. The checkpoint round trip takes 43.8 ms.
3. Each mutant fails tests, out of 22 tests and 70 assertions in the two namespaces:
   1. The final check removed: 11 failures and 3 errors.
   2. The check applied in local mode too: 2 failures.
   3. `track-pushed` not applied: 1 failure.
   4. A commit recorded without a push: 1 failure.
   5. `track-unpublished` not applied: 1 failure.
   6. The final check reads `:execution/unpersisted-phases`: 6 failures and 2 errors.
   7. A clean worktree clears the set: 5 failures.
   8. A held commit adds nothing: 9 failures and 1 error.
4. stratum-lint check, then `--fix` on a copy: no finding, and `--fix` changes nothing. clj-kondo: no error or
   warning.
5. After the review of 8376a7a230:
   1. `workspace_test`, `oci_cli_test`, `executor_test`, `interface_test`, `worktree_detached_persist_test`,
      `worktree_test`, `oci_cli_security_gate_test` and `oci_cli_fake_runtime_test`: 237 tests, 870 assertions, no
      failure. `dag_task_execution_test`, `environment_notifications_test`, `gate_denied_persist_test`,
      `runner_environment_persist_test`, `runner_environment_test` and `runner_extended_test`: 82 tests, 218
      assertions, no failure.
   2. The new `workspace_test` test takes 0.3 ms and the changed `oci_cli_test` test 0.4 ms, warm. The latter
      stubs the container's git config count, as its neighbours do, so it starts no runtime process.
   3. Mutants, each fails tests:
      1. The `(and push? …)` condition restored: 6 failures, out of 103 tests in `workspace_test` and
         `oci_cli_test`.
      2. A clean worktree reported as no changes whatever the remote holds: 12 failures and 1 error, out of 28
         tests in `workspace_test`.
   4. stratum-lint check, then `--fix` on a copy: no finding. clj-kondo: no error or warning.

## Deployment Plan

No configuration change. A governed DAG task that completes with work no push carried now fails, and its
dependents do not run. Before, it reported done and its dependents started from a branch without that work. The
task's log already has the `:workflow/persist-rejected` warning for each failed push. Its error now names the
branch and phases.

## Related Issues/PRs

1. The capsule merge of a task's parents (#3361) checks each parent against the commit its task pushed. The
   workflow PR after this one passes that commit, `:task-commit-sha`.
2. For that PR: a task's release pushes its own pull request branch, not the task's branch. Dependents resolve and
   pin the task's branch, `task/<environment-id>`, so `:task-commit-sha` is the last commit pushed there, never the
   release push's.

## Checklist

- [x] A governed DAG task whose work is not on the remote at its end fails, with a typed anomaly from the catalog
- [x] A failed push that a later push makes good stays a warning
- [x] Local mode is unchanged
- [x] The last pushed commit is recorded only when a push succeeded
- [x] A commit held back from the remote at the task's end fails the task like a failed push
- [x] A rejected push stays failing through a later held boundary, with or without a new commit
- [x] A held persist of a clean worktree reports HEAD held back when the remote lacks it
- [ ] Every Copilot finding fixed or answered
