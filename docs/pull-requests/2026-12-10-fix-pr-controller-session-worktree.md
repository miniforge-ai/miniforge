<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(pr-lifecycle): run fix-loop agent sessions in the PR's worktree

## Overview

`fix-loop/run-fix-loop` now gives its generate-fn `:execution/worktree-path`, set to the loop's `:worktree-path`.
The PR lifecycle controller's `handle-ci-failure!` and `handle-review-feedback!` gave the fix loop a context with
only `:worktree-path`, and the implementer's artifact session reads only `:execution/worktree-path`, so each fix
session was created in the process's cwd instead of the PR's worktree.

## Motivation

The path from either handler to the session:

1. `handle-ci-failure!` calls `fix-loop/fix-ci-failure` and `handle-review-feedback!` calls
   `fix-loop/fix-review-feedback`, each with `{:worktree-path ... :logger ... :event-bus ...}`.
2. Both call `run-fix-loop`, which passes that context through `generate-fix` and `loop/run-simple` to the
   controller's `:generate-fn`.
3. The generate-fn the task-executor gives the controller (`generate/create-generate-fn`, from
   `runner/run-pr-lifecycle!`) merges the context into its own inner loop and calls `agent/invoke` on the
   implementer with it.
4. The implementer calls `artifact-session/with-session`. On a host (not governed) run it reads only
   `:execution/worktree-path`; without it `create-session!` gets no `:workdir` and uses `user.dir`.

The session's workdir is the MCP context server's `--workdir` (the `context_write` target), the PreToolUse hook's
`--root`, and the directory of the pre-session snapshot. The implementer's own working directory comes from
`workspace/resolve-execution-workdir`, which also accepts `:worktree-path`, so the agent ran in the worktree while
its session pointed at the cwd.

## Changes in Detail

1. `run-fix-loop` binds `agent-context`: its `context` with `:execution/worktree-path` set to `:worktree-path`
   when that is given. `generate-fix` gets `agent-context`; the rest of the loop still reads `context`. The
   docstring of `:worktree-path` says so.
2. The fix is in the fix loop, not at the two controller call sites. `controller.clj` uses 7 layers (rule 210
   allows 3), so the pre-commit stratum gate refuses any commit that stages it (SL003) until it is split.
   `run-fix-loop` is the one place that knows the worktree it applies and commits to and hands the context to
   the agent, so all of its callers get the key: both controller handlers, `fix-merge-conflict`, and the PR
   monitor's change-request handler.

## Behavior changes

1. A fix session's MCP workdir, hook root and snapshot are the worktree. As in the workflow's implement phase,
   the session also reads role artifacts from the worktree's `.miniforge/` and writes the Codex and Cursor
   project configs there for the session (removed or restored when it ends). `commit-fix` stages only the
   artifact's files, so these are not committed.
2. A caller's own `:execution/worktree-path` is replaced by the loop's `:worktree-path`. No caller on main sets
   it; #2263 sets it to the same value.

## Reachability on main

No production run reaches the controller's handlers today. They are called only from `run-lifecycle!`, which
only `runner/run-pr-lifecycle!` calls. Nothing outside task-executor requires any of its namespaces, and
`run-pr-lifecycle!` calls `(pr/subscribe! event-bus bridge-fn)` with two arguments, while `subscribe!` takes three
or four, so it throws `ArityException` before `run-lifecycle!`. This PR fixes the handlers for when that path is
wired; it does not fix the runner. #2739 tracks wiring or removing it. The PR monitor's change-request handler
does reach `run-fix-loop` in production, so it gets this fix now.

## Testing Plan

New `task-executor` test namespace `pr-fix-session-test`. Each test builds a controller as `run-pr-lifecycle!`
does (the task's worktree, `generate/create-generate-fn` on `llm/mock-client`) and stubs only
`artifact-session/create-session!`, which records its `:workdir` and throws, so no agent runs and nothing is
committed or pushed:

1. `ci-fix-session-runs-in-the-worktree-test`: every session `handle-ci-failure!` creates gets the worktree.
2. `review-fix-session-runs-in-the-worktree-test`: the same for `handle-review-feedback!`.

On main both fail: the sessions get no `:workdir` (`#{nil}`). Each asserts on the set of workdirs, so a run
that creates no session also fails.

Run on the JVM: `controller-test`, `fix-loop-test`, `fix-loop-stage-test`, `ci-fix-prompt-test`,
`integration-test`, `monitor-handlers-test`, the controller's two anomaly tests and every task-executor test
namespace pass.

## Deployment Plan

No deployment or migration.

## Related Issues/PRs

1. #2263 (open, `fix/pr-monitor-cli-wiring`) fixes the same gap in the PR monitor's change-request handler by
   adding `:execution/worktree-path` at its `run-fix-loop` call. With this PR that line is redundant and harmless.
2. #2267 (merged) made the task-executor generate-fn pass the caller's context, with the worktree, to the
   implementer.

## Checklist

- [x] Both controller handlers' sessions are created in the PR's worktree
- [x] New tests fail on main
- [x] Commit under 200 reportable lines
- [x] `bb pre-commit` passes
- [ ] CI green
- [ ] Copilot review addressed
