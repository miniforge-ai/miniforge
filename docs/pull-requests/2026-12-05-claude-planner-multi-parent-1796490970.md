<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): the planner lists every dependency a task needs

## Overview

The planner prompt still states the v1 DAG rule: a task's
`:task/dependencies` "MUST contain at most ONE entry", and a plan with
more is "REJECTED at plan-validation time with `:anomalies/dag-non-forest`".
On main the orchestrator runs such plans: `dag-plan/log-multi-parent-detected!`
only logs `:dag/multi-parent-detected`, and `dag-sub-workflow/task-sub-opts`
starts a task with two or more dependencies from a merge of their branches
(`dag-merge/merge-parent-branches!`).

The prompt now asks the planner to list each task whose code a task builds
on, and to keep independent tasks unchained.

## Motivation

Linux dogfood loop. The rule changes the plan in two ways:

- Run 15 (`n08-privacy-retention`): the plan chained seven tasks
  A → B → … → G, though task D (evidence-bundle) shared no file with A–C
  (event-stream). Task A failed at the redirect cap, and B–G failed with it
  without running.
- Run 16 (`n10-tool-execution-audit`): task 3's description says it
  "depends on both schema (task 1) and events (task 2), but single-parent
  constraint chains it through task 2 ... so task 1 completes by stratum
  ordering". Its `:task/dependencies` holds task 2 only. Stratum does not
  order it: `dag-plan/wire-stratum-deps` adds dependencies only to a task
  that lists none. Task 3 starts from task 2's branch, which does not hold
  task 1's schemas, and it can start before task 1 ends.

## Changes in Detail

`components/agent/resources/prompts/planner.edn`, version 2.6.0:

- Rule 4 (cross-component wiring): the wiring task lists each task whose
  code it calls, in place of "exactly ONE upstream task".
- Rule 6, renamed "Dependencies name only the work a task needs": a task
  with one dependency starts from that task's branch, a task with two or
  more from a git merge of their branches, and a task's branch holds no
  work from a task it does not depend on. It says not to chain independent tasks, gives `A → X, B → X`
  as the shape for a task that needs two independent tasks, and asks for
  disjoint `:task/exclusive-files` between independent tasks so the merge
  is clean.
- The `:task/stratum` field note says the executor adds dependencies only
  for a task above stratum 0 that lists none, and that a task listing
  dependencies depends on those alone. It said the executor auto-wires
  dependencies between strata.
- The note after the example plan explains that `ccc` lists only `bbb`
  because `bbb` depends on `aaa`, and drops the claim that listing both
  fails the plan.

`components/agent/test/ai/miniforge/agent/prompts_test.clj`:
`single-parent-rule` matches the three passages, and
`test-planner-prompt-allows-several-dependencies` checks that the planner
prompt holds none of them.

Behavior changes:

- Plans can now list several dependencies for a task, so more tasks start
  from a merge of their parents' branches. A merge conflict goes to the
  resolution loop (`merge-resolution/resolve-conflict!`); a conflict it
  cannot resolve fails the task before the task runs.
- A task with several dependencies opens its release PR against the run's
  spec branch (`dag-sub-workflow/resolve-task-pr-base-branch`), not a
  parent's pushed branch. On a detached checkout, or when release cannot
  fetch the spec branch, the PR targets the repository's default branch.
  Either way the PR shows its parents' commits until they merge into its
  base.

Not changed:

- `dag-plan/plan-task->dag-task` does not copy `:task/merge-strategy` to
  the DAG task, so every multi-parent task merges with the default
  `:git-merge`. The prompt does not offer the key.
- `dag-executor`'s `validate-dag-forest` docstring and the
  `:validate/multi-parent` and `:resolve/multi-parent` messages still
  describe the v1 rule. Nothing rejects a plan with them: the orchestrator
  calls the validator only to log, and `task-sub-opts` routes a
  multi-parent task to the merge path before `resolve-base-branch` would
  return the anomaly.

## Testing Plan

- `test-planner-prompt-allows-several-dependencies` fails on main's prompt
  and passes on this branch.
- Mutations, each checked against the test's regex: restoring the old
  rule 4 sentence, the old rule 6 sentence, or the old example note each
  matches.
- `prompts-test`, `planner-test`, and the multi-parent workflow tests
  (`merge-parent-branches-integration-test`, `dag-task-execution-test`,
  `dag-orchestrator-test`): 76 tests, 338 assertions, 0 failures.

## Deployment Plan

Merge to main. The planner reads the prompt at run time; no configuration
or data changes.

## Related Issues/PRs

Base branch: `main`. Depends on: none.

- #2638: the planner keeps each task's tests in the task that writes the
  code (an earlier planner prompt fix).

## Checklist

- [x] The planner prompt no longer limits a task to one dependency
- [x] The prompt says stratum adds dependencies only to a task that lists none
- [x] The new test fails with any of the three old passages restored
