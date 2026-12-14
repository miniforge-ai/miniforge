<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): a DAG task with no files of its own takes its spec's scope

## Overview

`dag-sub-workflow/task-sub-input` builds each DAG task's sub-workflow input.
It set `:files-in-scope` only from the task's `:task/exclusive-files`. A task
that lists no files now takes the parent spec's declared scope
(`[:execution/input :intent :scope]`) instead. A task that lists files keeps
its own, as before.

## Motivation

The review phase needs a scope. The reviewer's `effective-review-scope` tries
`:task/scope`, then `:task/files-in-scope`, then the `:scope` of
`:task/intent`, and throws `IllegalArgumentException`
(`:reviewer.scope/missing`) when all three are empty. A DAG sub-workflow's
input never carried the parent's `:intent`, so for a task without
`:task/exclusive-files` all three were empty.

A spec whose own `:plan/tasks` list no files hits this on every task. The
review phase fails with `:anomalies.review/reviewer-failed` after implement and
verify have both passed, and the task's work is lost. In a dogfood run of
`work/bb-task-message-catalog.spec.edn` (27 tasks), two tasks passed implement
and verify (26 and 49 minutes of verify), then failed review twice each with
"Reviewer requires a non-empty :scope on the review task". Five specs in
`work/` have `:plan/tasks` and no task files, and every one declares an
`:intent :scope`:

| Spec | Tasks |
|------|-------|
| `bb-task-message-catalog` | 27 |
| `control-plane-completion` | 5 |
| `tui-ws4-governance-surface` | 4 |
| `wire-self-repair-chain` | 4 |
| `tui-ws5-attention-intervention` | 3 |

The spec's scope is what the same review uses when the spec runs without a DAG,
since the top-level input carries `:intent` and `review_task` passes it as
`:task/intent`.

## Changes in Detail

### `components/workflow`

- `dag_sub_workflow.clj`: new private `task-files-in-scope` returns the task's
  `:task/exclusive-files`, or the parent's `[:execution/input :intent :scope]`
  when the task lists none. An empty list counts as none. `task-sub-input`
  sets `:files-in-scope` from it, and its docstring states the rule.

### `components/phase-software-factory`

- `implement.clj`: the comment on the DAG task's files says they can be the
  spec's scope.

### Tests

- `dag_orchestrator_test.clj`: `task-sub-input-files-in-scope-test` covers a
  task with files (its own files win), a task with none or an empty list (the
  spec's scope), and no files with no spec scope (no `:files-in-scope`). The
  two spec-scope assertions fail on the old code. Two Layer 0 factories,
  `spec-run-context` and `task-def-with-files`, build the inputs.

## What else reads `:files-in-scope`

Only tasks that list no files see a change. For them:

- Review: `review_task` passes the list as `:task/files-in-scope`, the
  reviewer's second level, so the review has a scope and runs.
- Implement: `implement.clj` passes it as `:task/files-in-scope`, and the
  implementer prompt lists it as the task's files. Implement's context pack is
  unchanged: `resolve-files-in-scope` reads `[:context :files-in-scope]` and
  `[:intent :scope]`, not this key.
- Explore reads `:files-in-scope`, but a DAG sub-workflow's pipeline drops
  `:explore`, `:plan` and `:observe`.

DAG scheduling reads `:task/exclusive-files` on the task definition, not the
sub-input, so which tasks run together is unchanged.

A spec scope can name a glob such as `tasks/*.clj`. The reviewer matches scope
entries as exact files or directories, so a glob entry matches nothing. Every
file the task changed outside the declared scope is still added to the
effective scope, so those files are reviewed.

## Not in this PR

A task with no files whose spec declares no `:intent :scope` still reaches
review with no scope and fails there, after implement and verify. Failing such
a plan before implement would save that work; it is a separate change.

## Testing

- `clojure -M:dev:test` on the 18 `ai.miniforge.workflow.dag-*-test`
  namespaces plus `phase-software-factory` `implement-test` and
  `explore-test`: 204 tests, 734 assertions, 0 failures.
- The new test against the old `dag_sub_workflow.clj`: 2 failures, both
  spec-scope assertions.
- `clj-kondo` on the changed files: 0 errors, 0 warnings.
