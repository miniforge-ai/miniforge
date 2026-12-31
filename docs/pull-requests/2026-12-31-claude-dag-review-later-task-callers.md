<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(review): a DAG task's review warns on a caller a later task adds

## Overview

A plan can build one path over several tasks: one task writes a reader, and a
later task adds the command that calls it. The reviewer blocks new code that
nothing calls, so it blocked the first task for a caller that the plan gives
to a later one. Each DAG task now carries the plan's tasks that depend on it,
and its reviewer reads them. A missing caller or writer that one of those
tasks is planned to add is a warning that names the task. The review of the
whole run gets no such list, so it still blocks on the gap.

## Motivation

A dogfood plan for `miniforge policy compile <url>` gave its source-reader
task the criterion that the command fetches and compiles a remote document.
The plan builds the command in later tasks: the compiler, the interface
re-exports and the CLI. Review of the reader task blocked twice on New code
that nothing calls. The agent then added the interface namespace, the work of
a later task, and broke 10 tests. An earlier run failed the same way on
interface re-exports whose caller came in the next task.

Only a task that depends on this one, directly or through others, starts from
a branch with its code. So only such a task can add the caller; a task that
runs beside it cannot.

## Changes in Detail

| File | Change |
|------|--------|
| `components/workflow/src/ai/miniforge/workflow/dag_plan_dependents.clj` | New. `add-dependent-tasks` gives each task `:task/dependent-tasks`: the description, criteria and planned files of every task that reaches it through `:task/deps`, in plan order. A task nothing depends on gets no key |
| `components/workflow/src/ai/miniforge/workflow/dag_plan.clj` | `plan->dag-tasks` adds the dependents last, after the creator dependencies, so they follow the final `:task/deps` |
| `components/workflow/src/ai/miniforge/workflow/dag_sub_workflow.clj` | `task-sub-input` passes `:task/dependent-tasks` into the task's sub-workflow |
| `components/phase-software-factory/src/ai/miniforge/phase_software_factory/review_task.clj` | `build-review-task` passes it on to the reviewer |
| `components/agent/src/ai/miniforge/agent/reviewer/prompts.clj` | `build-review-prompt` renders each dependent with its files and criteria. A dependent with no description renders as an empty bullet |
| `components/agent/resources/prompts/reviewer.edn` | A rule, A path a later task completes: a gap that a listed task is planned to fill is a `:warning` naming that task. A Tasks That Depend on This One section, and a line under the criteria that points to the rule |
| `components/workflow/test/ai/miniforge/workflow/dag_plan_dependents_test.clj` | New. A chain, a diamond, a task with no dependents, and the summary's keys |
| `components/workflow/test/ai/miniforge/workflow/dag_orchestrator_test.clj` | `task-sub-input` passes the key, and `plan->dag-tasks` attaches it for an edge the creator rule adds |
| `components/phase-software-factory/test/ai/miniforge/phase_software_factory/task_criteria_test.clj` | The reviewer's task carries the dependents |
| `components/agent/test/ai/miniforge/agent/reviewer/prompts_test.clj` | The section renders before the code, and neither it nor the criteria line appears without dependents |
| `docs/pull-requests/2026-12-31-claude-dag-review-later-task-callers.md` | This doc |

The key is `:task/dependent-tasks`, not `:task/dependents`, which
`supervisory-state` already uses for a vector of task ids.

## Trade-off

With pull requests on, each task opens its own. A task whose caller comes in a
dependent's pull request now passes review. Its pull request can then carry
code that nothing calls until the dependent's pull request lands. If the
dependent fails, the run fails, but that pull request stays open with the
uncalled code. If every task passes and the caller never comes, the review of
the whole run blocks the run.

## Testing Plan

- [x] `dag-plan-dependents-test`, `dag-orchestrator-test`,
  `task-criteria-test` and `prompts-test`: 56 tests, 236 assertions. One
  assertion fails, on main's code too. The box that ran them has git 2.43,
  which refuses `--no-lazy-fetch`. So `brick-exists-at` counts every brick
  absent, and `plan-to-dag-tasks-adds-creator-deps-test` gains an edge.
  CI's git is newer.
- [x] On main's code, the new assertions fail: 7 of them, across the other
  three namespaces. `dag-plan-dependents-test` cannot load there.
- [x] clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files`: no findings.
  cljfmt: no changes.

## Deployment Plan

None.

## Related Issues/PRs

The rules this one narrows are New code that nothing calls (#3670) and A read
with no writer (#3604).

## Checklist

- [x] Tests ship with the change
- [x] No new layer in a changed file
