<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): a governed DAG task merges its parents in its capsule

## Overview

A governed DAG task with more than one dependency no longer runs the host merge of its parents. `task-sub-opts` passes
its capsule the parents' branches and the commits their tasks pushed, as `:workspace/merge-parents`, and the capsule
merges them when it is acquired (`capsule-merge/merge-parents!`, #3361). A merge error there fails the task with the
DAG's multi-parent anomaly for that error. A local run's task merges on the host as before.

## Motivation

1. A governed task pushes its branch to the run's remote; the host repository does not have it. The host merge of a
   governed fan-in task therefore could not resolve its parents and failed the task with
   `:anomalies/dag-multi-parent-branch-unresolvable`.
2. #3361 added the merge in the capsule and #3366 gave each governed task's result the commit it pushed
   (`:task-commit-sha`). This PR connects them.
3. #3366's `test-a-governed-task-whose-last-push-failed-fails` and `test-a-governed-task-whose-last-commit-was-held-fails`
   show a task whose work is not on the remote fails, so a registered parent's commit is on its branch.

## Changes in Detail

1. `dag-loop/register-batch-branches!` records each task's `:task-commit-sha` as `:commit-sha` in the branch registry.
2. `dag-sub-workflow/task-sub-opts`, in a governed run, for a task with more than one dependency. The run is governed
   when its `:execution/opts` carry `:execution-mode :governed`, the value the task's own environment is acquired by:
   1. Reads each dependency's registered branch and commit, in dependency order, and drops a later parent at the same
      commit as an earlier one (`dag/collapse-duplicate-tips`).
   2. One parent left: `:branch` is that parent's. More: `:branch` is the first parent's, and
      `:workspace/merge-parents` lists every parent's branch and commit.
   3. A dependency with no branch or commit recorded gives `:dag/merge-anomaly`, so the task fails before anything is
      acquired: `:anomalies/dag-multi-parent-branch-unresolvable` with `:merge/reason :not-pushed` and the new
      message `:dag.merge/parent-not-pushed`.
   4. A stopped run gives `:anomalies/dag-merge-stopped` before anything is acquired, as the host merge's stop check
      does.
   5. A `:task/merge-strategy` other than `:git-merge` gives `:anomalies/dag-multi-parent-strategy-unsupported`, with
      `:merge/supported #{:git-merge}`, before anything is acquired.
3. `runner-preparation/acquire-environment` and `runner-environment/acquire-execution-environment!` pass
   `:workspace/merge-parents` into the capsule's environment config.
4. New `dag-merge-capsule-anomaly` namespace: `acquisition-anomaly` maps the error code of an acquisition failure to
   the multi-parent anomaly the host merge gives for the same failure, keeping the error's message, parents, conflicted
   paths and git output. `:merge-parent-stale` and `:merge-parent-unresolvable` both map to branch-unresolvable, with
   `:merge/reason :stale` or `:unresolvable`. Kubernetes' `:merge-parents-unsupported` maps to strategy-unsupported.
5. `dag-task-execution/execute-single-task` fails a task whose acquisition failed with such an error with that anomaly
   under `:merge/anomaly`, as a host merge failure does, and marks it as no rate limit. It catches the acquisition
   failure with a slingshot selector on `:anomalies.executor/acquisition-failed`; other failures, an interrupt among
   them, are handled as before. `run-mini-workflow` marks a task failed by `:dag/merge-anomaly` before its sub-workflow
   as no rate limit too.
6. `configurable-dag/build-dag-context` gives the DAG context the run context's `:execution/opts` and
   `:execution/input`, as a standard run's DAG context holds them: a task reads its run options from the first and,
   when those name no repository, its `:repo-url` from the second.
7. `I-DAG-MULTI-PARENT-MERGE` gains §7.2.1 on governed runs.

## Behaviour difference from a local run

1. A governed task whose parents conflict fails with the conflicted paths. No resolution loop runs: the host loop edits
   a host worktree, which a governed run does not use for the task's work.
2. The capsule merges with ort or octopus only, so a governed task that asks for `:sequential-merge` is refused as
   strategy-unsupported; a local run's task still gets the sequential merge.

## Limits

1. A run resumed from a checkpoint registers only the tasks it runs again. A governed multi-parent task whose parent
   finished in an earlier attempt fails with `:merge/reason :not-pushed` and names that parent.
2. Kubernetes capsules refuse merge parents, so a governed multi-parent task there fails as strategy-unsupported.
3. The DAG's combined output after its last tasks still uses the host merge. A later PR handles it for governed runs.

## Follow-up

1. A sequential merge in the capsule, for governed tasks that ask for `:sequential-merge`.

## Testing

1. Component rows (`dag-governed-parents-test`, `dag-merge-capsule-anomaly-test`, `dag-task-execution-test`):
   1. A governed task passes both parents with their commits in dependency order, and the host merge never runs.
   2. A parent the registry lacks, or one with no commit, fails the task with the not-pushed anomaly and no `:branch`.
   3. Two parents at one commit collapse to `:branch` alone.
   4. A local task still calls the host merge and passes no merge parents.
   5. A governed run's DAG context takes the capsule merge, for a standard run (`execution-dag/dag-context` over
      `create-context`) and for a configurable run (`execute-dag-for-plan` with the run's flat options). The other
      rows' standard-run contexts are built the same way.
   6. The capsule's environment config, built through `acquire-environment`, holds the first parent's branch and both
      parents.
   7. Each capsule merge error code maps to its category; another code, or a failure that is no acquisition failure,
      maps to nothing.
   8. A capsule conflict thrown by `environment-records/build` fails the task with the conflict anomaly, its message
      and its paths.
   9. The registry records the commit a task last pushed.
   10. A stopped run's governed task gets the merge-stopped anomaly and no parents.
   11. A governed task asking for `:sequential-merge`, or an unknown strategy, is refused naming `:git-merge`.
   12. A governed task whose unpushed parent's id reads like a rate limit fails with the not-pushed anomaly, as no rate
       limit, and its sub-workflow does not run.
   13. Each failure in a task's run reaches its own handler: a capsule merge error, an acquisition failure with no
       merge error, an interrupt (which stays set), an ex-info and an exception.
   14. A governed run whose repository URL is only in its input gives that URL to its task's run, for a standard and
       a configurable run, each context built by its run kind's builder.
2. Project row `dag-governed-parents-integration-test`, with real git: governed tasks `:a` and `:b` push their branches
   to a remote; task `:c` gets both parents at the commits on the remote, and the host repository has no merge ref.
3. The four namespaces above plus `dag-orchestrator-test`, `dag-task-environment-test`,
   `merge-parent-branches-integration-test` and the configurable-run suites (`configurable-dag-test`,
   `configurable-dag-stop-test`, `configurable-test`, `configurable-integration-test`): 108 tests, 439 assertions, 0
   failures.
4. 29 mutants, one per changed behaviour, each killed by a new row.
5. Warm timings, best of three: each component row under 3 ms; the project row 962 ms, so it is under
   `projects/miniforge/test`.

## Size

538 reportable lines in ten commits, merges of #3687 and a merge of main, measured against main, under the 600-line budget.

## Related Issues/PRs

1. #3361 added the capsule merge; #3366 added `:task-commit-sha`.

## Checklist

- [x] A governed multi-parent task's capsule gets its parents with their pushed commits
- [x] A capsule merge error fails the task with the multi-parent anomaly for that error
- [x] A local task still merges on the host
- [x] Each behaviour change has a test, and a mutant each test kills
