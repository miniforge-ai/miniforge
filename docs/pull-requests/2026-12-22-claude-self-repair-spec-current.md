<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# chore(work): bring the self-repair chain spec up to date with main

## Overview

Updates `work/wire-self-repair-chain.spec.edn` so its description and task
text match the code on main. Its first task asked for the `:error` handler
to be wired into both `execute-enter` and `execute-leave`; main already
does it for `execute-enter`, so the task now covers `execute-leave` only.
File and function names that moved are corrected in the other tasks.

## Motivation

Agents read a spec's task descriptions as the state of the code. This
spec says `execute-enter` "never calls the interceptor's :error function",
but on main it does. A reviewer reading that text took the existing
branch for new code and denied an unchanged path. The repo's spec-authoring rules say to
remove completed work and to name functions, not stale locations.

## Changes in detail

- Description, point 1: `execute-enter` in `execution_lifecycle.clj`
  calls the handler when `:enter` throws; `execute-leave` does not.
- Description, point 2: the workaround detector is already tried when an
  agent call throws (`try-self-healing-on-failure` in the agent
  component's core namespace); no workflow namespace calls it when a
  phase fails.
- Description, point 3 and the forward-repair-context task:
  `task-sub-opts` is in `dag_sub_workflow.clj`, not `dag_orchestrator.clj`.
  The list of what it forwards now matches the code, including that it
  deliberately does not forward the parent's executor, environment id or
  worktree path.
- Scope: `dag_orchestrator.clj` replaced by `dag_sub_workflow.clj`, and
  `execution_lifecycle.clj` added, since the first two tasks change it.
- `:invoke-phase-error-handlers`: describes what `execute-enter` already
  does and asks for the same in `execute-leave`. The removed reference to
  `determine-next-index`, which no longer exists, is replaced by
  `recorded-result` in `execution_step.clj`, which keeps a `:retrying`
  status so the phase does not advance. Adds a test case for an
  interceptor with no `:error` handler.
- `:trigger-workaround-detector-on-phase-failure`: the integration point
  names `process-phase-result` in `execution_lifecycle.clj` and the
  detector's interface function.

The task ids, dependencies, constraints and the remaining two tasks'
requirements are unchanged.

## Testing plan

- The spec file reads as EDN.
- Each name the spec now uses was checked on main: `execute-enter`,
  `execute-leave` and `process-phase-result` in `execution_lifecycle.clj`;
  `execution-error-handler/invoke`; `recorded-result` in
  `execution_step.clj`; `task-sub-opts` and its forwarded keys in
  `dag_sub_workflow.clj`; `error-implement` and `error-release`;
  `try-self-healing-on-failure` in the agent component; and
  `self-healing.interface/detect-and-apply-workaround`, which no workflow
  namespace calls.
- `bb work:queue` produces no change to `work/QUEUE.md` beyond the
  trailing blank line `bb fmt:md` removes; the spec's title and priority
  are unchanged.

## Deployment plan

None.

## Related work

None.

## Checklist

- [x] No commented-out tests
- [x] No behaviour change
- [x] Focused PR
