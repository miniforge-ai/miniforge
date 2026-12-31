<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): a DAG's terminal result lists its failed task ids

## Overview

When any task fails, `dag-finalize/finalize-dag` now returns `:failed-task-ids`: every failed task id, sorted by
text. That includes a task that never ran because a dependency failed. The CLI already reads this key, and until
now nothing wrote it.

## Motivation

`display_result_facts/extract-failed-tasks` reads `[:execution/dag-result :failed-task-ids]`. Nothing on main
writes that key. `finalize-dag` returns a count, `:tasks-failed`, and `:task-failures`, which has a message for
each failed task that ran. A dependent of a failed task is marked failed by `propagate-failures` in `dag_loop`
but never runs, so it is missing from `:task-failures`. `finalize-dag` already receives the full set as
`all-failed`.

So two readers on main get nothing:

1. The run summary's failed-task line (`display_summary_lines/failed-task-lines`, "Failed tasks: …") never
   prints.
2. `execution/failed-task-ids` in the `workflow run --output json` document that #3353 adds is always empty.

## Changes in Detail

1. `dag_finalize.clj`: `finalize-dag` adds `:failed-task-ids (vec (sort-by str all-failed))` when `all-failed` is
   not empty, the same way it adds `:task-failures`. It sorts by text so that ids of any type compare. The
   docstring says what the key holds and how it differs from `:task-failures`.
2. `dag_finalize_test.clj`: the stand-in plan task takes dependencies, and there is a new test, described below.

`cancelled-dag-result` builds on `finalize-dag`, so a stopped run's result has the key too. `dag-execution-error`,
the result of a DAG that could not run, is unchanged.

## Testing Plan

1. JVM, `components/workflow`, `dag_finalize_test`:
   1. New: `execute-plan-as-dag` runs a plan with a stubbed `execute-single-task`, as the file's existing test
      does. One task fails, one depends on it, and one succeeds. `:failed-task-ids` is the failed task and its
      dependent, sorted. `:task-failures` is the failed task alone.
   2. A result with no failed task has neither `:task-failures` nor `:failed-task-ids`.
2. Mutants: with the key removed, with only the tasks that ran (`:task-failures`' ids), and with the key always
   present. Each fails one assertion.
3. The 12 namespaces in `components/workflow` and `bases/cli` whose tests run a DAG or read its terminal
   result: 100 tests, 377 assertions, no failure. The new test takes under 1 ms, warm.
4. stratum-lint check, then `--fix` on a copy: no finding, and `--fix` changes nothing. clj-kondo: no error or
   warning.

## Deployment Plan

No configuration change. The run summary of a DAG run with a failed task now prints its failed-task line, which
lists every failed task, dependents included.

## Related Issues/PRs

1. #3353 adds the `workflow run --output json` document, whose `execution/failed-task-ids` reads this key. It
   merges after this PR. Its test fixture then changes to this shape.

## Checklist

- [x] `finalize-dag` lists every failed task id, a failed task's dependents included
- [x] The test builds the result from a DAG run, not a hand-written map
- [x] Each mutant fails the tests
- [ ] Every Copilot finding fixed or answered
