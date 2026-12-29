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
A parent recorded with no branch is handled as a fresh run handles it. A parent that finished earlier with no record
at all fails its dependent with a message to rerun the workflow from the start.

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
      batch's results. A task that finished with no branch is recorded as `{}`. A task an earlier attempt finished keeps
      the record the resume brought, and none when it brought none. The checkpoint keeps that result.
   3. `workflow-resume/extract-completed-dag-branches` reads each entry from a task's `:dag/task-completed` event,
      whose result carries the task's branch and commit, or `{}` for a task with no branch. It keys each entry by the
      task id in the form the DAG keys its tasks by: a file event holds a UUID id as a string, which it reads as the
      UUID. The rule is the plan's (`normalize-task-id`), now in `workflow.task-id` and exported by the workflow's
      checkpoints interface, so both read task ids one way.
   4. `workflow-resume/extract-completed-dag-tasks` and `extract-dag-pause-info` read the completed task ids of the
      `:dag/task-completed` events and of the last `:dag/paused` event by the same rule. A resume takes its completed
      ids from them when the checkpoint holds none, and they then match the plan's ids. A resume of a DAG with UUID
      task ids now skips the tasks its events record as finished.
2. Restoring:
   1. `workflow-resume/reconstruct-context` returns `:completed-dag-branches`: the event entries, under the paused
      result's. `mf resume` passes them to the run as `:pre-completed-dag-branches`.
   2. The spec resume (`resume-workflow-from-spec!`) reads them from the checkpoint through the new
      `dag-resume-branches/resume-context`, which the workflow's resume interface now exports, and passes them the
      same way.
   3. `execution-dag/dag-context` and `configurable-dag/build-dag-context` put them in the DAG context as
      `:pre-completed-branches`, and `dag-loop/execute-dag-loop` registers those with a branch before its first batch.
   4. The spec resume reads the checkpoint only: its completed task ids come only from a rate-limit pause's result,
      which holds the entries too, so ids and entries come from one record. A run stopped by its time limit or a
      crash leaves no completed ids there, so a spec resume runs every task again and refuses none. `mf resume` takes
      both ids and entries from the run's events as well, under the paused result's.
   5. A resume uses only the records of the tasks it keeps completed (`dag-resume-branches/resume-records`), so a task
      it runs again, as after `mf resume --from-phase plan`, decides its branch in its new run. The registry's
      seeding, the missing-record check and a pause's record all read the records through it.
3. A missing record: `task-sub-opts` fails a task whose dependency finished in an earlier attempt and has no record
   and no registry entry. The anomaly is `:anomalies/dag-multi-parent-branch-unresolvable`, reason `:not-recorded`,
   with the catalog message `:dag.merge/parent-not-recorded`: "Parent task {parent} finished in an earlier attempt,
   but its branch was not recorded. Rerun the workflow from the start." A checkpoint written before this change holds
   no records, so a spec resume from one gives this for any dependent of an earlier task. A dependency recorded as
   `{}` gets no registry entry, so its dependent gets the base a fresh run gives it. A task finishes with no branch in
   a local run whose environment acquisition failed and was tolerated.
4. The checkpoint read sits in a new namespace because `dag-resilience` is over the stratum layer budget.

## Testing

1. `dag-resume-branches-test`:
   1. A resumed local run: the child of a task that finished earlier forks from its branch.
   2. A resumed governed run: a fan-in task gets both earlier parents with their commits.
   3. A parent finished earlier with no entry, for one parent and two, local and governed: the child fails with the
      not-recorded anomaly and gets no branch. A parent finished in the current attempt with no branch does not fail
      its child.
   4. A pause after one task finished in an earlier batch and one in the current batch: both entries; `{}` for a task
      of this attempt with no branch and for an earlier one recorded so; nothing for an earlier one with no record or
      the rate-limited task.
   5. A parent recorded with no branch, for one parent in either mode and two in a governed run: the child gets the
      base a fresh run gives it, no not-recorded anomaly, and the registry holds no entry for the parent.
   6. The workflow's resume interface with a checkpoint holding entries returns them, and without one an empty map.
   7. Both DAG contexts built from a resumed run's opts hold the entries.
   8. Through each run kind's real builder (`execution-dag/dag-context` over `create-context`, and
      `execute-dag-for-plan` with the run's flat options), a resumed governed run's records reach its tasks: a child
      of a recorded parent gets its branch, and a child of a parent with no record fails as not recorded.
   9. A resume rewound to the plan, through each run kind's real builder: the tasks run again with no branch, and their
      dependent gets the base a fresh run gives it, local and governed.
2. `workflow-resume.core-test`: entries from completed-task events only, `{}` for one with no branch, and from a
   paused checkpoint's result in `reconstruct-context`; the interface export.
3. Project row `dag-task-completed-branches-integration-test`: task results built by
   `workflow-result->dag-result`, written by `dag-loop/emit-completed-checkpoints!` through the file sink and read
   back with `read-workflow-events-by-id`, give each task's branch, PR branch and commit, and `{}` for a task with no
   branch. A second row: a checkpoint whose completed task ids are UUIDs and those tasks' file events, through
   `reconstruct-context`, `create-context` and `execution-dag/dag-context`, give the dependent its parent's written
   branch. A third: the same with a checkpoint holding no completed ids; the resume's DAG runs only the dependent, which
   gets its parent's written branch. A fourth: a written `:dag/paused` event's UUID task ids come back as UUIDs from
   `reconstruct-context`. Best warm runs of three: 29 ms, 20 ms, 25 ms and 14 ms; they write files, so they are under
   `projects/miniforge/test`.
4. `resume-test` (`mf resume`) and the new `resume-from-spec-test` (spec resume): the rerun's options carry the entries.
5. Twenty-eight mutants, installed in memory, each killed by one of those rows: no missing-record check, the check on
   every dependency, the record ignored, a `{}` record registered, the pause without entries, with only the
   registry's or only the batch's, without `{}` for a task with no branch, or with `{}` for an earlier task with no
   record, the records a resume uses not limited to its completed tasks, the checkpoint read dropped or reading another
   key, the interface on the old function, each DAG context and CLI path dropping the entries or the earlier task ids,
   the anomaly's reason, the event filter, event task ids read without the plan's rule (for the branches, the completed
   ids and the pause's ids), `{}` dropped from the events,
   the PR branch, and `reconstruct-context` ignoring the checkpoint. With each restored, the 156 tests of those
   namespaces and the rate-limit, resilience, configurable-DAG, governed-parents, task-execution, orchestrator and
   runner-context tests pass: 647 assertions. Each new component row runs in under 10 ms.
6. The workflow component and project test namespaces fail on the same tests as on main, and on no others.

## Size

559 reportable lines in eleven commits, five merges of #3690 and a merge of main, measured against main, under the
  600-line budget.

## Related Issues/PRs

1. #3690 passes a governed task's parents to its capsule; this PR gives it those parents on a resume.

## Checklist

- [x] A resumed run restores and registers its finished tasks' entries
- [x] A missing entry fails the dependent with a rerun message
- [x] Each behaviour change has a test, and a mutant each test kills
