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
runs no remote command. With a clean worktree it reports HEAD held back, and its phase counts as unpublished unless
HEAD is the commit the run last put on the branch, so a commit the agent made itself counts as held.

Each boundary persist that pushes, or finds the branch already at HEAD, now also records that commit
(`:execution/pushed-sha`), and a done task carries the last one as `:task-commit-sha`.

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
to commit returns ok. That ok clears the unpersisted phase, though HEAD never reached the remote.

The second gap was that answer itself. A held persist of a clean worktree reported no changes whatever HEAD held.
From an empty set, a commit the agent made itself, or a branch never published, was never tracked, and the task
reported done without its work on the remote. A held persist still runs no remote command. With a clean worktree
`git-persist!` now reports HEAD held back, and `track-unpublished` compares it with the commit this run last put on
the branch: the same commit adds nothing, any other adds the phase. A pushing persist that finds the branch at HEAD
reports `:on-remote? true`, which clears the set as a push does.

## Changes in Detail

1. `workspace.clj`, `git-persist!`: a held persist (`:push? false`) runs no remote command, with or without changes,
   so in the capsule it resolves no git credential. With a clean worktree it reads HEAD (`git rev-parse HEAD`, a
   local command) and returns `{:persisted? true :pushed? false}` with that commit, committing and pushing nothing.
   A pushing persist of a clean worktree still runs `ls-remote` first. When the remote branch is at HEAD it returns
   `{:no-changes? true :on-remote? true}` with HEAD as `:commit-sha`, where `:commit-sha` was nil; otherwise it
   pushes. A failed `ls-remote`, or a HEAD that cannot be read, is `:persist-pending-failed`, so the boundary does
   not read it as nothing to do. A failed `git add -A` is the error, and no other command runs after it, pushing or
   held; a pushing persist ran `ls-remote` after one before.
2. `dag_task_execution.clj`:
   1. New `unpushed-work-anomaly`. For a completed run in governed mode with `:execution/unpublished-phases`, it
      returns `{:anomaly/category :anomalies/dag-task-work-not-pushed}` with a catalog message
      (`:dag/task-work-not-pushed`), `:task/branch` and the phases, sorted.
   2. `run-mini-workflow` fails the task with it rather than reporting done. A done task carries
      `:task-commit-sha` from `:execution/pushed-sha`, and `workflow-result->dag-result` passes it on.
   3. `workflow-result->dag-result` already passes any `:anomaly/category` map through as the error's message,
      and keeps it under `:merge/anomaly`. So the new anomaly reaches the DAG's result with no change there.
   4. The failure carries `:rate-limited? false`, which `workflow-result->dag-result` and the DAG's batch loop
      already honor. Its message names the branch and phases, and the DAG's rate-limit check reads only text, so a
      branch such as `task/rate-limit` would otherwise pause the DAG as if the provider had throttled it.
   5. Release opens its pull request on its own branch before the task branch's last persist. When that persist
      fails or is held, the failure carries the pull request (`:pr-info`), and `workflow-result->dag-result` copies
      it into the error's data.
3. `runner_environment.clj`:
   1. New `track-pushed` sets `:execution/pushed-sha` to the commit a boundary persist pushed, or to HEAD when it
      found the branch already there (`:on-remote?`). A held commit (`:pushed? false`), a skipped or a failed
      persist keep the last one.
   2. New `track-unpublished` adds the phase to `:execution/unpublished-phases` when its persist did not put its
      work on the remote: it was skipped, failed or threw, or held HEAD back. A persist that pushed, or found the
      branch at HEAD, clears the set, since every earlier commit is in HEAD. Two outcomes leave the set as it was:
      the local tier's nothing to do, which asks no remote, and a held persist whose HEAD is the commit this run
      last put on the branch (`:execution/pushed-sha`). A held persist that committed has a new HEAD, so only one
      with nothing to commit can match. `track-unpersisted` is unchanged, so a later commit message still names
      only phases whose work it commits.
4. `runner_phase_step.clj`: `execute-phase` applies `track-unpublished` and `track-pushed` after
   `track-unpersisted`, to the same persist result.
5. The anomaly carries `:execution/unpublished-phases`, and its message names them. The catalog text says the work
   was not pushed and no later push carried it.
6. `context.clj` documents both new keys. They live only in a run's context, not in its checkpoint
   (`persisted-execution-keys` does not list them), and are read only for a DAG task's result. A DAG task always
   starts with an empty set, since no DAG task starts from a checkpoint: `task-sub-opts` passes no resume options,
   and a resumed parent runs each unfinished task fresh. A future DAG-task resume would need to decide what to
   carry.
7. `dag_finalize.clj`, `task-failure`: a failed task's entry in `:task-failures` carries the pull request its
   failure names. It stays out of `:pr-infos`, which observe and the PR train read as delivered work.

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
      5. A last boundary held with nothing new to commit, at the commit implement pushed: done, with that commit.
         The same after a push rejected at implement: the task fails, naming both phases.
      6. A held commit and a later pushing boundary that finds the branch already at HEAD: done, with that commit.
      7. A held commit and a later boundary that pushes: done, with the later commit.
      8. Local mode with a held and an unpersisted phase: done, as before.
      9. A held last boundary on `task/rate-limit`: the message alone reads as a rate limit, the task's
         result is judged no rate limit, and a one-task plan fails instead of pausing.
      10. Release opened a PR and its boundary persist was held, or failed: the task fails with that PR on its
          failure and on its `:task-failures` entry, and `:pr-infos` leaves it out.
   2. `runner_environment_persist_test`:
      1. `track-pushed` records a pushed commit and a HEAD found on the remote, and keeps the last one for a held
         commit, the local tier's nothing to do, a rejected and a skipped persist.
      2. `track-unpublished` adds the phase for a held commit, a rejected and a skipped persist, keeps the set
         through the local tier's nothing to do, and clears it on a push and on a HEAD found on the remote.
      3. A held persist whose HEAD is the run's last pushed commit adds nothing; at another commit, or with nothing
         pushed yet, it adds the phase.
      4. Two `execute-phase` steps, with the phase step and the boundary persist stubbed: a rejected push, then a
         pushed one. The phase is unpersisted and unpublished after the first, both cleared after the second, and
         the commit recorded.
2. JVM, `components/dag-executor`:
   1. `workspace_test`, with a stubbed exec-fn: a held persist, with changes and with a clean worktree, runs no
      `ls-remote` and no push. With a clean worktree it reports HEAD held back and commits nothing; a HEAD that
      cannot be read is `:persist-pending-failed`. A pushing persist of a clean worktree with the branch at HEAD:
      `:no-changes?` and `:on-remote?`, with HEAD. A failed `git add -A`, pushing or held: the add error, and no
      other command.
   2. `oci_cli_test`: a held capsule persist, with changes and with a clean worktree, resolves no git credential
      and runs no `ls-remote`.
3. Mutants, each run against the two namespaces above:
   1. The final check removed.
   2. The check applied in local mode too.
   3. `track-pushed` not applied in `execute-phase`.
   4. A commit recorded without a push.
   5. `track-unpublished` not applied in `execute-phase`.
   6. The final check reads `:execution/unpersisted-phases` instead.
   7. `track-unpublished` clears the set on a clean worktree.
   8. `track-unpublished` adds nothing for a held commit.
   9. A held persist of a clean worktree runs `ls-remote`.
   10. A held persist with changes runs `ls-remote`.
   11. A held persist of a clean worktree reported as no changes.
   12. A pushing persist that finds the branch at HEAD without `:on-remote?`.
   13. `:on-remote?` does not clear the set.
   14. A held persist at the last pushed commit adds its phase.
   15. A held persist at any commit adds nothing.
   16. `track-pushed` does not record a HEAD found on the remote.
   17. A pushing persist runs `ls-remote` after a failed stage.
   18. A persist reads HEAD after a failed stage.
   19. The unpushed-work failure without `:rate-limited? false`.
   20. `workflow-result->dag-result` drops a failed task's `:pr-info`.
   21. The unpushed-work failure without the PR.
   22. `task-failure` drops the PR.
   23. `aggregate-results` adds a failed task's PR to `:pr-infos`.

   Mutants 9 to 23 run against `workspace_test`, `oci_cli_test`, `runner_environment_persist_test` and
   `dag_task_execution_test`.
4. The workflow namespaces whose tests run a phase step, a boundary persist or a DAG task. Results are under Results
   below.
5. stratum-lint check, then `--fix` on a copy: no finding, and `--fix` changes nothing. clj-kondo: no error or
   warning.

### Results

1. `dag_task_execution_test`, `runner_environment_persist_test`, `checkpoint_store_test`,
   `runner_iteration_control_test`, `runner_extended_test`, `runner_environment_test`,
   `environment_notifications_test`, `stop_signal_test`, `dag_orchestrator_test`, `dag_resilience_failover_test`,
   `dag_finalize_test` and `runner_test`: 180 tests, 533 assertions, no failure.
2. The new tests take 0.1 ms to 0.2 ms each, warm.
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
5. After the reviews of 8376a7a230 and 9bfe1449bf, on the final code:
   1. `workspace_test`, `oci_cli_test`, `executor_test`, `interface_test`, `worktree_detached_persist_test` and
      `worktree_test`, with `dag_task_execution_test`, `environment_notifications_test`, `gate_denied_persist_test`,
      `runner_environment_persist_test`, `runner_environment_test`, `runner_extended_test` and
      `checkpoint_store_test`: 296 tests, 952 assertions, no failure, with the checkpoint keys dropped.
   2. The new and changed tests take 0.0 ms to 0.2 ms each, warm. The changed `oci_cli_test` test stubs the
      container's git config count, as its neighbours do, so it starts no runtime process.
   3. Mutants 9 to 16 each fail tests, out of 127 tests in the four namespaces they run against: 3, 3, 1, 1, 3, 3,
      13 and 2 failures or errors, in that order.
   4. stratum-lint check, then `--fix` on a copy: no finding, and `--fix` changes nothing. clj-kondo: no error or
      warning.
6. After Copilot's review of bb1b85b6f8:
   1. The 13 namespaces of item 5.1 with `dag_finalize_test`, `runner_dag_context_test`,
      `configurable_dag_stop_test` and `dag_orchestrator_test`: 347 tests, 1117 assertions, no failure.
   2. The new tests take 0.1 ms to 8.7 ms each, warm.
   3. Mutants 17 to 23 each fail tests, out of 130 tests in the four namespaces they run against: 1, 2, 3, 4, 4, 2
      and 2 failures, in that order.
   4. stratum-lint check, then `--fix` on a copy: no finding, and `--fix` changes nothing. clj-kondo: no error or
      warning.

## Deployment Plan

No configuration change. A governed DAG task that completes with work no push carried now fails, and its
dependents do not run. Before, it reported done and its dependents started from a branch without that work. The
task's log already has the `:workflow/persist-rejected` warning for each failed push. Its error now names the
branch and phases.

## Known Limits

A held persist with nothing to commit counts as unpublished when its HEAD differs from the commit this run last put
on the branch, even when the remote branch is already at HEAD because something outside this run put it there. If
no later boundary pushes or finds the branch at HEAD, the task fails although its work is on the remote. In a
completed run only an unreadable secrets scan holds the last boundary: a phase a gate denied does not end a
completed run, since its `:on-fail` goes to an earlier phase and the phases after that run again. So this needs the
scan to fail to read the capsule checkout at the last boundaries while the persist's own git commands work.

## Related Issues/PRs

1. The capsule merge of a task's parents (#3361) checks each parent against the commit its task pushed. The
   workflow PR after this one passes that commit, `:task-commit-sha`.
2. For that PR: a task's release pushes its own pull request branch, not the task's branch. Dependents resolve and
   pin the task's branch, `task/<environment-id>`, so `:task-commit-sha` is the last commit pushed there, never the
   release push's.
3. #3428, a separate PR from main, lists in the CLI summary the pull requests a failed DAG's finished tasks
   opened. A failed task's own pull request, which this PR keeps on its `:task-failures` entry, is not among them.

## Checklist

- [x] A governed DAG task whose work is not on the remote at its end fails, with a typed anomaly from the catalog
- [x] A failed push that a later push makes good stays a warning
- [x] Local mode is unchanged
- [x] The last pushed commit is recorded only when a push succeeded
- [x] A commit held back from the remote at the task's end fails the task like a failed push
- [x] A rejected push stays failing through a later held boundary, with or without a new commit
- [x] A held persist runs no remote command; with a clean worktree it reports HEAD held back
- [x] A held persist at the commit the run last put on the branch adds no unpublished phase
- [x] A pushing persist that finds the branch at HEAD clears the unpublished phases
- [x] A failed `git add` runs no further command
- [x] Unpushed work is never judged a rate limit, and a PR release opened before it is on the failure
- [ ] Every Copilot finding fixed or answered
