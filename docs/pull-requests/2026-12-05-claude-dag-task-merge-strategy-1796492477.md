<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): a plan task's merge strategy reaches its DAG task

## Overview

The planner's task schema accepts `:task/merge-strategy`
(`:git-merge` or `:sequential-merge`), and
`dag-merge/merge-parent-branches!` reads it from the DAG task to choose how
a multi-parent task's parent branches merge. `dag-plan/plan-task->dag-task`,
which turns each plan task into a DAG task, did not copy the key, so every
multi-parent task merged with the default `:git-merge`. It now copies it,
as it does `:task/component`, `:task/exclusive-files` and `:task/stratum`.

## Motivation

Copilot found the dropped key while reviewing #2647, which removed the
planner prompt's single-parent rule. #2647 stopped the prompt from naming
the key, since setting it had no effect. This change makes the schema's
key do what the schema and `merge-parent-branches!` say it does.

## Changes in Detail

- `workflow/dag_plan.clj`: `plan-task->dag-task` adds
  `:task/merge-strategy` to the DAG task when the plan task has one.
- `workflow/dag_orchestrator_test.clj`:
  `test-plan-to-dag-tasks-forwards-merge-strategy` converts a plan whose
  third task depends on the first two and sets `:sequential-merge`, and
  checks the DAG task keeps both dependencies and the strategy.

Behavior change: a plan task that sets `:task/merge-strategy
:sequential-merge` now merges its parents one pairwise merge at a time
(`dag-merge-exec/run-sequential-merge!`) instead of in one `:git-merge`. A
plan task without the key merges with `:git-merge`, as before. The
planner's `validate-plan` checks the key against the `PlanTask` enum; a
plan built elsewhere with an unsupported value now gets
`dag-merge`'s strategy-unsupported anomaly for that task, where the value
was ignored before.

Not changed:

- Parent order. `dag-plan/validate-deps` returns `:task/deps` as a set,
  and `branch-registry/resolve-multi-parent-base` keeps that set's
  iteration order. Spec I-DAG-MULTI-PARENT-MERGE §3.1 passes parents in
  plan-declaration order, and sorts a set of dependencies by the `str` of
  each task id. Neither holds today, for either strategy; that belongs in
  its own change.
- The planner prompt still does not name the key.

## Testing Plan

- `test-plan-to-dag-tasks-forwards-merge-strategy` passes; with the
  `dag_plan.clj` line removed it fails at the strategy assertion.
- `dag-orchestrator-test`: 32 tests, 102 assertions, 0 failures.

## Deployment Plan

Merge to main. No configuration or data changes.

## Related Issues/PRs

Base branch: `main`. Depends on: none.

- #2647: the planner prompt lists every dependency a task needs.

## Checklist

- [x] A plan task's `:task/merge-strategy` reaches its DAG task
- [x] Plans without the key convert as before
- [x] The new test fails without the change
