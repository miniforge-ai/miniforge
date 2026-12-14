<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): the DAG keeps verify's judgement that a task's error is no rate limit

## Overview

When a DAG task fails on verify's error and verify judged that error not a
rate limit, the DAG's batch loop now counts the task as failed. Before, the
loop read the error's text again, and a test named for rate limits or a
line number holding 429 sent the task to rate-limit recovery: a cooldown,
a backend switch or a paused run.

## Motivation

Copilot's review of #2803 found the path. #2803 lists compile errors, with
their line numbers and causes, in verify's summary of a run that failed
outside any test. Verify does not read that summary as a rate limit, and
`extract-sub-workflow-error` already keeps verify's judgement when it looks
for a rate-limit message (#2663). But when the run records no execution
error, `extract-sub-workflow-error` falls back to the first phase error,
which can be verify's summary. `workflow-result->dag-result` passes it on
as a plain message, and `dag-resilience/rate-limit-error?` matches it
against the DAG's rate-limit patterns without verify's judgement.

A run records no execution error when its last failed phase took the
machine straight to `:failed`: for example, a workflow whose verify has no
`:on-fail`. The shipped workflows send a failed verify back to implement,
and running out of redirects records an execution error, so they do not
reach this path. The counted-failure summary reaches it the same way: a
failing test named `rate-limit-retry-test` reads as a rate limit.

## Changes in Detail

1. `components/workflow/src/ai/miniforge/workflow/runner_failure_source.clj`:
   `verify-judged-no-rate-limit?` is true when a message is verify's error
   message and verify judged it not a rate limit or judged it a timeout:
   the same judgement `rate-limit-message` already honours.
2. `components/workflow/src/ai/miniforge/workflow/dag_task_execution.clj`:
   - `run-mini-workflow` marks a failed sub-workflow's result
     `:rate-limited? false` when its message is one verify judged so.
   - `workflow-result->dag-result` copies that mark into the DAG error's
     data.
3. `components/workflow/src/ai/miniforge/workflow/dag_loop.clj`:
   `analyze-batch` runs `resilience/analyze-batch-for-rate-limits` on the
   batch's other results and counts a task marked `:rate-limited? false`
   as another failure, whatever its message reads like.
   `execute-dag-loop` calls it in place of the resilience function.
4. `components/workflow/test/ai/miniforge/workflow/dag_task_execution_test.clj`:
   - the mark is carried for verify's error that verify judged not a rate
     limit, and not for verify's error with no such judgement or for
     implement's error. Implement's `false` is not taken, as in
     `rate-limit-message`: its matcher misses wordings the DAG reads.
   - a one-task plan whose task failed on such a verify error fails and
     does not pause; one whose task failed on implement's error pauses.

## Why the check is in the loop

`dag-resilience/rate-limit-error?` is the natural place. But
`dag_resilience.clj` already fails stratum-lint on main: its declared
layers number 4, and the pre-commit autofix infers 6 from its own call
graph. Any commit that touches it is rejected until the namespace is
split, which is a larger move than this fix. `dag_loop.clj` calls the
classifier once and lints clean.

## What this does not change

1. Messages verify judged a rate limit, and implement's errors, are
   still read by the DAG as before.
2. A run that records an execution error still reports it, as #2663 left
   it.
3. `dag-resilience` itself is unchanged.

## Testing Plan

1. `clojure -M:dev:test` on `dag-task-execution-test`,
   `dag-resilience-failover-test`, `dag-resilience-detection-test`,
   `dag-resilience-execution-test`, `dag-orchestrator-test`,
   `failure-attempt-test`, `stop-signal-test` and
   `dag-operator-control-test`: 93 tests, 350 assertions, 0 failures,
   0 errors.
2. Against the source without this change, 3 assertions fail: the mark on
   verify's error, and the one-task plan with verify's error, which pauses
   instead of failing.
3. clj-kondo and stratum-lint (check and autofix) on the changed files:
   clean, no rewrite.

## Deployment Plan

No configuration change. Takes effect on the next DAG run.

## Related Issues/PRs

1. #2803 lists compile errors in verify's summary; Copilot's review of it
   found this path.
2. #2663 made `extract-sub-workflow-error` keep verify's judgement when it
   picks a rate-limit message.

## Checklist

1. [x] Tests added and passing.
2. [x] PR doc added.
