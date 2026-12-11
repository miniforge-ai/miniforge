<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# chore: remove the unused task-executor component

## Overview

`components/task-executor` is removed. Nothing required any of its
namespaces, and its entry point could not run. Its one test of live code,
the check from #2740 that PR fixes run in the PR's worktree, moves to
pr-lifecycle and no longer goes through task-executor.

## Motivation

Issue #2739 found that `task-executor.runner/run-pr-lifecycle!` calls
`pr-lifecycle/subscribe!` with two arguments where it takes three, so it
throws before the lifecycle starts, and has done so since #120. No base or
component requires a task-executor namespace.

The issue asked whether to wire the component in or remove it. Nothing
calls it, and the no-dead-code standard deletes an unused, broken parallel
path.

No other code drives the PR lifecycle yet either. The software factory's
PR monitor phase (`phase-software-factory.pr-monitor`) calls
`workflow.dag-monitor/monitor-dag-prs`, which creates a pr-lifecycle
controller for each DAG task's PR. Its loop merges only controllers
already marked ready, and nothing marks them ready or runs a fix loop.
Issue #2750 tracks that gap. Its fix belongs in that loop, where DAG task
PRs are monitored, not in a second runner.

## Changes in Detail

1. `components/task-executor` is deleted: its source, tests and
   `config/task-executor/defaults.edn`.
2. Its entries are removed from `workspace.edn`, the `:dev` and `:test`
   aliases of the root `deps.edn` (paths and local-root entries), the
   `bb miniforge` task's classpath in `bb.edn`, and the `miniforge`,
   `miniforge-core` and `miniforge-tui` project `deps.edn` files.
3. `pr-lifecycle/test/.../fix_session_worktree_test.clj` (new) replaces
   `task-executor/test/.../pr_fix_session_test.clj`. It builds a
   controller with a recording generate-fn and checks that every agent
   call of a CI fix and a review fix is given the PR's worktree as
   `:execution/worktree-path`. The old test reached the same fix loop
   through task-executor's generate-fn.
4. `specs/informative/I-TASK-EXECUTOR.md` moves to `specs/deprecated/`,
   with its status set to Deprecated, and `specs/SPEC_INDEX.md` lists it
   there. `docs/design/task-snapshot-history.md` no longer names the
   runner as a live environment caller.
5. The two open GitLab specs (`work/gitlab-support.spec.edn` and
   `work/gitlab-support-tasks.spec.edn`) drop `components/task-executor/`
   from their scope. Their task-executor criteria now name pr-lifecycle,
   so an agent running them does not target a deleted component.

Dated documents that mention the component (the February gap analysis,
PR logs, archived specs, `PR_TASK_EXECUTOR.md`) are records of their time
and are left as written. Docstrings in `spec-parser` still name
"task-executor pre-flight" among `parse-spec-file`'s callers. Its
`core.clj` spans six strata, so the stratum gate refuses any edit to it
until that namespace is split.

## Testing Plan

1. The pr-lifecycle suite passes, including the moved test.
2. `bb poly:check` passes with the component gone.
3. `git grep` finds no `ai.miniforge.task-executor` namespace reference
   outside the dated documents above.

## Deployment Plan

None. No running code path reached the component.

## Related Issues/PRs

1. Closes #2739.
2. #2740 added the fix-session test that moves here.
3. #2750: the PR monitor phase never advances its controllers.

## Checklist

- [x] No namespace requires the removed component
- [x] The fix-loop worktree check still runs
