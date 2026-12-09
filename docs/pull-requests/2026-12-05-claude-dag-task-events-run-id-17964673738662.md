<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): a spec run's DAG task events carry the run's id

## Overview

The DAG orchestrator reads the run's id from `:workflow-id` on the context
it is given. The configurable path (`configurable/build-dag-context`) and
the CLI plan executor set it. The runner's path,
`execution-dag/try-dag-execution`, passed the workflow context as it was;
that context holds the run's id as `:execution/id` and has no
`:workflow-id`. Every DAG started on this path ran with a nil run id.
Spec runs take it: `execution-step` calls `try-dag-execution` after the
plan phase, and run 11's events include the `:workflow/dag-considered`
event that only `try-dag-execution` emits.

`try-dag-execution` now passes `execute-plan-as-dag` a context with
`:workflow-id` set from `:execution/id`, as the other callers do.

## Motivation

Linux dogfood loop, run 11 of `n04-kubernetes-diff-parsing`. Task 1 failed
at the redirect cap. The run's output showed only `:dag-execution-failed`
with `:tasks-failed 3`; the parent run's events had no `:dag/task-failed`
event. The event, with the message "Exceeded 5 redirects", was in
`~/.miniforge/events/operator/` with `:workflow/id` nil. No run's event
directory on this machine holds a `:dag/task-completed` or
`:dag/task-failed` event; the operator directory holds every one, each
with a nil `:workflow/id`.

What reads `:workflow-id` on the DAG context:

- `dag-loop/execute-dag-loop`: the `:workflow/id` of `:dag/task-completed`
  and `:dag/task-failed`, and, through `dag-rate-limit`, of `:dag/paused`.
  With nil, the file sink stores them as cross-workflow operator events,
  outside the run's events.
  `workflow-resume`'s `extract-completed-dag-tasks` reads
  `:dag/task-completed` from the run's events when the checkpoint holds no
  completed task ids, so it found none there.
- `dag-merge`: the run segment of the multi-parent merge ref and temporary
  merge worktree path. With nil it used `dag-merge-anomaly/fallback-run-id`
  ("no-run-id"), which that var's docstring expects mostly in test
  scaffolding.
- `dag-plan/plan->dag-tasks`: `:parent-workflow-id` in each task's
  `:task/context`. Nothing reads it.

## Changes in Detail

- `workflow/execution_dag.clj`: new Layer 0 `dag-context` returns the
  context the orchestrator reads: `:workflow-id` from `:execution/id`, and
  `:pre-completed-ids` from the resume option, as the removed
  `ctx-with-resume` binding in `try-dag-execution` set it.
  `try-dag-execution` passes `(dag-context ctx)` to
  `dag-orch/execute-plan-as-dag`. `ctx` itself is unchanged; the
  dag-considered and dag-activated events and the success and failure
  transitions still use it.

Alternative not taken: reading `(or (:workflow-id context) (:execution/id
context))` in the DAG loop. Every caller already supplies `:workflow-id`
except this one, and three readers use it (the loop, `dag-merge`,
`dag-plan`); a fallback in one reader leaves the other two with nil.
Setting it where the context is built keeps `:workflow-id` the one key the
orchestrator reads.

Behavior changes, for runs on this path (the configurable and CLI plan
paths already set the id):

- `:dag/task-completed`, `:dag/task-failed` and `:dag/paused` carry the
  run's id and are stored with the run's events.
- Multi-parent merge refs and temporary merge worktrees are named under
  the run's id rather than "no-run-id". A merge cached under "no-run-id"
  by an earlier run is not reused.

Not changed: the run's final error still reports only task counts for a
failed DAG; the per-task messages are in the `:dag/task-failed` events
this change puts in the run's events.

## Testing Plan

New `workflow/runner_dag_context_test.clj` drives `try-dag-execution` with
a context from `context/create-context`, a two-task plan, and a stand-in for
`execute-single-task` where one task succeeds and one fails with "Exceeded 5
redirects":

- `test-dag-task-events-carry-the-run-id`: one `:dag/task-completed` and
  one `:dag/task-failed`, each with the run's id as `:workflow/id`.
- `test-dag-skips-the-tasks-a-resume-restored`: with the succeeding task in
  `:pre-completed-dag-tasks`, only the failing task runs. The
  `:pre-completed-ids` handoff moved into `dag-context` and had no test in
  the workflow component.

Mutations, each reverted:

- `:workflow-id` removed from `dag-context`: the first test fails with
  `#{nil}` for the events' ids, the value the run 11 events had.
- `:pre-completed-ids` removed from `dag-context`: the second test fails;
  both tasks run.

Suites:

- `runner-dag-context-test`, `dag-activation-diagnostics-test`,
  `dag-operator-control-test`, `dag-orchestrator-test`,
  `dag-success-next-phase-test`, `dag-terminal-checkpoint-test`,
  `runner-extended-test`, `configurable-dag-stop-test`,
  `cost-unavailable-metrics-test`, `tokens-unavailable-metrics-test`: pass.

## Deployment Plan

Merge to main. No configuration or data changes. Events already stored in
the operator directory stay there.

## Related Issues/PRs

Base branch: `main`. Depends on: none.

- #2641: a run the redirect cap fails records why. The sub-workflow's
  `:execution/errors` holds the cap error and the task's failure message
  is "Exceeded 5 redirects"; this change puts that task event with the
  run's events.

## Checklist

- [x] The runner's DAG context carries the run's id as `:workflow-id`
- [x] Tests drive `try-dag-execution` for the run id and the resume ids
- [x] Each test fails with its part of `dag-context` removed
