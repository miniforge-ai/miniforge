<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(review): a DAG task's review lists the plan's other tasks

## Overview

A DAG task's reviewer read only the plan's tasks that depend on the task
under review (#3741). A missing caller or writer that one of them is planned
to add was a warning; any other gap blocked. Now the reviewer reads every
task of the plan whose work is not in the change. That is every task but the
task itself and those it depends on. So a writer planned in a task that runs
beside this one is a warning too. The review of the whole run still gets no
list, so it still blocks on a gap that no task filled.

## Motivation

In a dogfood run, a gate task read a value that another task of the plan
writes. That task did not depend on the gate task; the two met only in a
later integration task. The gate task's list held only its dependents, so
its reviewer blocked: nothing writes the value. The agent then wrote in a
docstring that the other task would write it, and the policy gate denied
that comment. The task ran out of redirects on a gap that the plan closed.

A writer does not need the reader's code. It writes a key that the reader
reads, and the two meet in the review of the whole run. So a task that runs
beside this one can fill that gap. A caller is different: only a task that
starts from this change sees its code. The rule leaves it to the reviewer to
judge, from each listed task's description, criteria and files, what that
task is planned to add.

A task the change depends on is left out, because its work is already in
the change. A task that depends on every other one, such as a final
integration task, gets no list.

## Changes in Detail

| File | Change |
|------|--------|
| `components/workflow/src/ai/miniforge/workflow/dag_plan_other_tasks.clj` | Was `dag_plan_dependents.clj`. `add-other-plan-tasks` gives each task `:task/other-plan-tasks`: the description, criteria and planned files of every other task it does not reach through `:task/deps`, in plan order. A task that reaches every other one gets no key |
| `components/workflow/src/ai/miniforge/workflow/dag_plan.clj` | `plan->dag-tasks` calls it in place of `add-dependent-tasks` |
| `components/workflow/src/ai/miniforge/workflow/dag_sub_workflow.clj` | `task-sub-input` passes `:task/other-plan-tasks` under the same condition as before: the run's tasks open no pull requests and its workflow has a review phase |
| `components/phase-software-factory/src/ai/miniforge/phase_software_factory/review_task.clj` | `build-review-task` passes the renamed key on |
| `components/agent/src/ai/miniforge/agent/reviewer/prompts.clj` | The section's template values and entry builder are renamed |
| `components/agent/resources/prompts/reviewer.edn` | The rule is now A path another task completes, and names the section Other Tasks in This Plan. The section says its tasks either build on the change or run beside it. The line under the criteria points to the renamed rule |
| `components/workflow/test/ai/miniforge/workflow/dag_plan_other_tasks_test.clj` | Was `dag_plan_dependents_test.clj`. A chain, a diamond whose middle tasks list each other, two unrelated tasks, a plan of one task, and the summary's keys |
| `components/workflow/test/ai/miniforge/workflow/dag_orchestrator_test.clj` | `task-sub-input` passes the renamed key. `plan->dag-tasks` leaves out of a task's list the dependency that the creator rule adds |
| `components/phase-software-factory/test/ai/miniforge/phase_software_factory/task_criteria_test.clj` | The reviewer's task carries the renamed key |
| `components/agent/test/ai/miniforge/agent/reviewer/prompts_test.clj` | The renamed section and rule render, and neither appears without the list |
| `docs/pull-requests/2027-01-01-claude-dag-review-plan-wide-tasks.md` | This doc |

The first commit widens the list and renames the key and functions in place.
The second moves the namespace to the name of what it computes.

## Cost

Each listed task adds its description, criteria and files to the review
prompt. In a plan of many tasks, a root task's list now holds nearly every
task, where before it held only its dependents.

## Testing Plan

- [x] `dag-plan-other-tasks-test`, `dag-orchestrator-test`, `prompts-test`,
  `reviewer-test` and `task-criteria-test`: 106 tests with 481 assertions,
  0 failures
- [x] With main's dependents-only choice in `outside-base?`,
  `dag-plan-other-tasks-test` and `dag-orchestrator-test` fail
- [x] clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files`: no findings.
  cljfmt: no changes

## Deployment Plan

None.

## Related Issues/PRs

This widens the list #3741 added. The rules it narrows are New code that
nothing calls (#3670) and A read with no writer (#3604).

## Checklist

- [x] Tests ship with the change
- [x] No new layer in a changed file
