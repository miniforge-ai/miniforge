<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): a configurable workflow's failed DAG names each failed task

## Overview

When a configurable workflow's plan runs as a DAG and a task fails, the
run records a `:dag-execution-failed` entry whose message is always
`Parallel task execution failed`. The DAG result already lists each failed
task with its message (`:task-failures`, added in #2645), and the runner's
DAG path puts them in its message through `dag-finalize/failure-message`.
The configurable path now does the same, for example
`Parallel task execution failed: task <id>: Exceeded 5 redirects`.

## Layer

Domain (workflow component internals). Base branch: `main`.

## Depends on

- #2692 (split `configurable` into three-layer namespaces), merged. Before
  it, a commit staging `configurable.clj` failed stratum-lint SL003.

## Motivation

PR #2645 named the failed tasks on the runner's DAG path and left the
configurable path out, because editing `configurable.clj` could not pass
the pre-commit hook. #2692 cleared that, so both paths now report a failed
DAG the same way.

## Changes in Detail

- `configurable-dag/dag-failure-error`: a failed DAG that is not a cancel
  gets `(or (dag-finalize/failure-message dag-result)
  (dag-execution-failed-message))` as its message. A result that lists no
  failed task (a pause, a stop, or the iteration cap) keeps the generic
  `:configurable/dag-execution-failed` message. The cancel branch is
  unchanged. The docstring states both cases.
- `configurable-dag` requires `dag-finalize`. `dag-finalize` requires no
  `configurable-*` namespace, so no cycle forms, and `dag-failure-error`
  stays at Layer 1.

The entry's `:type` stays `:dag-execution-failed`. Unlike
`execution-dag`, the configurable entry still carries no `:dag-result`;
the run context already holds it as `:execution/dag-result`.

## Testing Plan

`configurable-dag-stop-test` builds each DAG result with
`dag-finalize/finalize-dag`, the function that produces it in a real run:

- `failed-dag-names-its-failed-task-test` (new): a task that ran and
  failed, plus its dependent that never ran. The entry's message is
  `:dag/tasks-failed` naming that one task and its message.
- `failed-dag-still-records-dag-execution-failed-test` (updated): its
  hand-built result becomes a `finalize-dag` result that stopped with a
  task unreached and none failed, and it now also checks the message is
  `:configurable/dag-execution-failed`.

Each fails under a matching mutation, reverted after: with the source
change reverted, the new test fails on the generic message; with the
fallback removed, the updated test fails on a nil message.

On the JVM, `configurable-dag-stop-test`, `configurable-dag-test`,
`dag-finalize-test` and `configurable-test` pass (13 tests, 60
assertions).

## Deployment Plan

No deployment. The error entry's `:message` text changes for a failed
DAG that lists failed tasks; its `:type` does not.

## Related Issues/PRs

- #2645: `dag-finalize/failure-message` and the runner's use of it.
- #2692: the split this change needed.

## Checklist

- [x] `dag-failure-error` names failed tasks; the generic message stays the fallback
- [x] Tests build DAG results with `finalize-dag`; each fails under a mutation
- [x] Each file at most three layers; stratum-lint clean
- [x] `bb pre-commit` passes
- [ ] CI green
- [ ] Copilot review addressed
