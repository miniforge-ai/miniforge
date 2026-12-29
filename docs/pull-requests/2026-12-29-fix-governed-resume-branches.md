<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): a resumed DAG run restores its finished tasks' branches

## Overview

A resumed DAG run now restores the branch-registry entries of the tasks that finished in earlier attempts, and seeds
its registry with them before its first batch. A task whose parent finished earlier forks from that parent's branch,
and a governed task with several such parents gets their branches and pushed commits for its capsule merge (#3690).
A parent that finished earlier with no recorded entry fails its dependent with a message to rerun the workflow from
the start.

## Motivation

1. A dependent task's base comes from the run's branch registry: its parent's branch, or for a governed multi-parent
   task each parent's branch and pushed commit (#3690).
2. The registry is filled as tasks finish. A resumed run starts the dependents of tasks that finished in an earlier
   attempt, so it needs those tasks' entries from the earlier attempt's record.

## Changes in Detail

1. Recording:
   1. `dag-plan/branch-entry` gives a successful task result's entry: `:branch`, `:pr-branch` and `:commit-sha`.
      `dag-loop/register-batch-branches!` uses it.
   2. A rate-limit pause (`dag-rate-limit/handle-rate-limit-in-batch`) stores the completed tasks' entries under
      `:branches` in the paused DAG result (`dag-plan/dag-execution-paused`), from the registry and from the current
      batch's results. The checkpoint keeps that result.
   3. `workflow-resume/extract-completed-dag-branches` reads each entry from a task's `:dag/task-completed` event,
      whose result carries the task's branch and commit.
2. Restoring:
   1. `workflow-resume/reconstruct-context` returns `:completed-dag-branches`: the event entries, under the paused
      result's. `mf resume` passes them to the run as `:pre-completed-dag-branches`.
   2. The spec resume (`resume-workflow-from-spec!`) reads them from the checkpoint through the new
      `dag-resume-branches/resume-context`, which the workflow's resume interface now exports, and passes them the
      same way.
   3. `execution-dag/dag-context` and `configurable-dag/build-dag-context` put them in the DAG context as
      `:pre-completed-branches`, and `dag-loop/execute-dag-loop` registers them before its first batch.
3. A missing entry: `task-sub-opts` fails a task whose dependency finished in an earlier attempt and has no registry
   entry with `:anomalies/dag-multi-parent-branch-unresolvable`, reason `:not-recorded`, and the catalog message
   `:dag.merge/parent-not-recorded`: "Parent task {parent} finished in an earlier attempt, but its branch was not
   recorded. Rerun the workflow from the start." A checkpoint written before this change holds no entries, so a resume
   from one gives this for any dependent of an earlier task.
4. The checkpoint read sits in a new namespace because `dag-resilience` is over the stratum layer budget.

## Testing

1. `dag-resume-branches-test`:
   1. A resumed local run: the child of a task that finished earlier forks from its branch.
   2. A resumed governed run: a fan-in task gets both earlier parents with their commits.
   3. A parent finished earlier with no entry, for one parent and two, local and governed: the child fails with the
      not-recorded anomaly and gets no branch. A parent finished in the current attempt with no branch does not fail
      its child.
   4. A pause after one task finished in an earlier batch and one in the current batch: both entries, none for the
      rate-limited task.
   5. The workflow's resume interface with a checkpoint holding entries returns them, and without one an empty map.
   6. Both DAG contexts built from a resumed run's opts hold the entries.
2. `workflow-resume.core-test`: entries from completed-task events only, and from a paused checkpoint's result in
   `reconstruct-context`; the interface export.
3. `resume-test` (`mf resume`) and the new `resume-from-spec-test` (spec resume): the rerun's options carry the entries.
4. Seventeen mutants, installed in memory, each killed by one of those rows: no seeding, no missing-entry check, the
   check on every dependency, the pause without entries, with only the registry's or only the batch's, the checkpoint
   read dropped or reading another key, the interface on the old function, each DAG context and CLI path dropping
   the entries, the anomaly's reason, the event filter, the PR branch, and `reconstruct-context` ignoring the
   checkpoint. With each restored, the 148 tests of those namespaces and the rate-limit, resilience, configurable-DAG,
   governed-parents, task-execution, orchestrator and runner-context tests pass: 614 assertions. Each new row runs in
   under 2 ms.
5. The workflow component and project test namespaces fail on the same tests as on main, and on no others.

## Size

269 reportable lines in three commits and a merge of #3690, measured against #3690, under the 600-line budget.

## Related Issues/PRs

1. #3690 passes a governed task's parents to its capsule; this PR gives it those parents on a resume.

## Checklist

- [x] A resumed run restores and registers its finished tasks' entries
- [x] A missing entry fails the dependent with a rerun message
- [x] Each behaviour change has a test, and a mutant each test kills
