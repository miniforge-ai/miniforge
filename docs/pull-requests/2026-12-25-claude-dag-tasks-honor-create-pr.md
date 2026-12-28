<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): a DAG task opens a PR only if its run does

## Overview

Each task of a DAG run executes as a sub-workflow, with options from
`task-sub-opts`. That function set `:create-pr? true` for every task,
whatever the run's own `:execution/opts` said. A run started with
`:create-pr? false` therefore still pushed a branch and opened a PR for
each of its tasks.

`task-sub-opts` now takes `:create-pr?` from the run's
`:execution/opts`. An explicit `false` reaches every task. Unset, or
`true`, every task opens its PR as before.

## Motivation

The release phase already supports a run that opens no PR: with
`:create-pr? false` the release executor skips the `gh` auth check and
the push, opens no PR, and commits the task's work locally. A DAG run
could not use that mode, because each task's sub-workflow asked for a
PR again.

Where `gh` cannot authenticate, or the remote refuses the push, every
DAG task's release then fails at the auth check or the push. A failed task fails
its dependents, so such a run never gets past its first layer of tasks,
even when each task's work passes every gate.

A follow-up PR adds a `miniforge run` option that sets
`:create-pr? false`; this PR makes the setting reach the tasks.

## Changes in Detail

| File | Change |
|------|--------|
| `workflow/dag_sub_workflow.clj` | New private `run-opens-prs?`: false only when the run's `:execution/opts` has `:create-pr? false`. `task-sub-opts` sets each task's `:create-pr?` from it, in place of `true`; its docstring says where the value comes from. |
| `workflow/dag_orchestrator_test.clj` | `task-sub-opts-follows-the-run-create-pr-test`, with a `task-create-pr` helper: a run with `:create-pr? false` gives its tasks `false`; a run with `true`, with no value, or with no `:execution/opts` gives `true`; the single arity reads the run's value too. |

## Behaviour of a no-PR task in a DAG

- Its release commits its work and reports success with no PR, so the
  task completes. The "release with no PR is not done" failure applies
  only when `:create-pr?` is true.
- The DAG registers the task's local worktree branch as its dependents'
  fork point, as it does for a task that opened a PR. The registered
  PR branch is nil, so a dependent's PR base would fall back to the
  default branch; with `:create-pr? false` the dependent opens no PR
  either.

## Testing Plan

- `ai.miniforge.workflow.dag-orchestrator-test` passes. On the previous
  `task-sub-opts` the two `false?` assertions fail and the others pass.
- clj-kondo reports nothing on the changed files, and
  `bb lint:stratum-files` leaves them unchanged.

## Callers

The only production caller that passes `:create-pr? false` today, the
catalog factory, also sets `:disable-dag-execution true`, so it runs no
DAG tasks and nothing changes for it.

## Deployment Plan

None. A run's tasks follow its `:create-pr?` from the next run started.
Runs that do not set it behave as before.

## Related Issues/PRs

- A follow-up adds `miniforge run --no-pr`, which sets
  `:create-pr? false` for a spec run and a plan run; it depends on this
  PR.

## Checklist

- [x] Apache 2.0 headers unchanged on edited sources
- [x] Regression test fails on the previous `task-sub-opts`
- [x] `bb lint:stratum-files` leaves the changed files unchanged
- [x] clj-kondo clean on changed files
- [x] `ai.miniforge.workflow.dag-orchestrator-test` passes
