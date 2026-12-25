<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): a governed DAG task whose work is not on the remote fails

## Overview

This changes behaviour. A governed DAG task whose run completed while some phase's work never reached the
remote used to report done. It now fails with `:anomalies/dag-task-work-not-pushed`, naming its branch and those
phases. Its dependents do not run, and its branch is not registered for them.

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

## Changes in Detail

1. `dag_task_execution.clj`:
   1. New `unpushed-work-anomaly`. For a completed run in governed mode with `:execution/unpersisted-phases`, it
      returns `{:anomaly/category :anomalies/dag-task-work-not-pushed}` with a catalog message
      (`:dag/task-work-not-pushed`), `:task/branch` and the phases, sorted.
   2. `run-mini-workflow` fails the task with it rather than reporting done. A done task carries
      `:task-commit-sha` from `:execution/pushed-sha`, and `workflow-result->dag-result` passes it on.
   3. `workflow-result->dag-result` already passes any `:anomaly/category` map through as the error's message,
      and keeps it under `:merge/anomaly`. So the new anomaly reaches the DAG's result with no change there.
2. `runner_environment.clj`: new `track-pushed` sets `:execution/pushed-sha` when a boundary persist pushed a commit.
   A held commit (`:pushed? false`), a clean worktree, a skipped or a failed persist keep the last one.
3. `runner_phase_step.clj`: `execute-phase` applies `track-pushed` after `track-unpersisted`, to the same persist
   result.
4. `checkpoint_store_records.clj`: `:execution/pushed-sha` is checkpointed, so a resumed task keeps it.
   `context.clj` documents the key.

The check sits where a DAG task is judged done, not in the runner. A run's FSM reaches `:completed` inside the
phase step, before that step's boundary persist runs, and a terminal state is not rewritten
(`transition-to-cancelled` keeps one too). A run that is not a DAG task is unchanged; its release phase publishes
its work with its own push.

Local mode is not checked. It keeps work in a bundle, not on a remote, and its persist never pushes. A governed run
cannot skip its environment (`refuse-skipped-environment-conflict!`), so in governed mode a phase stays unpersisted
only when its persist was rejected, threw, or found a secret.

## Testing Plan

1. JVM, `components/workflow`:
   1. `dag_task_execution_test`:
      1. A governed run whose last two pushes failed: the task fails with the anomaly, naming its branch and both
         phases. No branch is registered, and a one-task plan reports it failed.
      2. A push rejected at one boundary and a later one that succeeds: the task is done with the later commit as
         `:task-commit-sha`, and its branch is registered.
      3. Local mode with an unpersisted phase: done, as before.
   2. `runner_environment_persist_test`:
      1. `track-pushed` records a pushed commit, and keeps the last one for a held commit, a clean worktree, a
         rejected and a skipped persist.
      2. Two `execute-phase` steps, with the phase step and the boundary persist stubbed: a rejected push, then a
         pushed one. The phase is cleared and the commit recorded.
   3. `checkpoint_store_test`: `:execution/pushed-sha` survives a checkpoint.
2. Mutants, each run against the two namespaces above:
   1. The final check removed.
   2. The check applied in local mode too.
   3. `track-pushed` not applied in `execute-phase`.
   4. A commit recorded without a push.
3. The workflow namespaces whose tests run a phase step, a boundary persist or a DAG task. Results are under Results
   below.
4. stratum-lint check, then `--fix` on a copy: no finding, and `--fix` changes nothing. clj-kondo: no error or
   warning.

### Results

1. `dag_task_execution_test`, `runner_environment_persist_test`, `checkpoint_store_test`,
   `runner_iteration_control_test`, `runner_extended_test`, `runner_environment_test`,
   `environment_notifications_test`, `stop_signal_test`, `dag_orchestrator_test`, `dag_resilience_failover_test`,
   `dag_finalize_test` and `runner_test`: 175 tests, 515 assertions, no failure.
2. The new tests take 0.1 ms to 40 ms each, warm. The slowest is the checkpoint round trip, at 39.8 ms.
3. Each mutant fails tests, out of 17 tests and 53 assertions in the two namespaces:
   1. The final check removed: 5 failures and 1 error.
   2. The check applied in local mode too: 2 failures.
   3. `track-pushed` not applied: 1 failure.
   4. A commit recorded without a push: 1 failure.

## Deployment Plan

No configuration change. A governed DAG task that completes with work no push carried now fails, and its
dependents do not run. Before, it reported done and its dependents started from a branch without that work. The
task's log already has the `:workflow/persist-rejected` warning for each failed push. Its error now names the
branch and phases.

## Related Issues/PRs

1. The capsule merge of a task's parents (`feat/capsule-parent-merge`) checks each parent against the commit its
   task pushed. The workflow PR after this one passes that commit, `:task-commit-sha`.

## Checklist

- [x] A governed DAG task whose work is not on the remote at its end fails, with a typed anomaly from the catalog
- [x] A failed push that a later push makes good stays a warning
- [x] Local mode is unchanged
- [x] The last pushed commit is recorded only when a push succeeded
- [ ] Every Copilot finding fixed or answered
