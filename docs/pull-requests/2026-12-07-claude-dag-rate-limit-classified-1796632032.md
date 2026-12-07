<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): a DAG task's test failure is not read as a rate limit

## Overview

A failed DAG task whose last verify names a failing test such as
`rate-limit-retry-test` is now reported and handled as a failed task. Before,
the DAG read the verify summary as a rate limit and sent the task to
rate-limit recovery.

## Motivation

When a DAG task's sub-workflow fails, `extract-sub-workflow-error` picks the
message the DAG reports for the task. It prefers any message that matches
`rate.?limit|429|hit your limit|quota.?exceeded`, from the run's error or from
any phase's error. The DAG then classifies the task with
`dag-resilience/rate-limit-error?`, which also reads that message for
rate-limit text.

Verify's error names the failing tests ("Tests failed: 1 failure(s),
0 error(s) Failing: ..."). A task that fails after its redirects, with a
failing test such as `rate-limit-retry-test` in its last verify, is therefore
reported with the verify summary instead of "Exceeded 5 redirects", and the
DAG sends it to rate-limit recovery. That recovery means a wait, a backend
switch or a pause, when the task should have failed.

Implement and verify already judge their own errors: each sets
`:rate-limited?` on the phase error. Verify sets it false when it counted
test failures or has test output. That judgment was not used here.

## Layer

Application (workflow component: DAG task result translation).

## Changes in Detail

- `components/workflow/src/ai/miniforge/workflow/runner_failure_source.clj`:
  new `rate-limit-candidates` (Layer 0). It returns the non-empty phase error
  messages, except those whose phase error has `:rate-limited? false`.
- `components/workflow/src/ai/miniforge/workflow/dag_task_execution.clj`:
  `extract-sub-workflow-error` searches the run's error and
  `rate-limit-candidates` for a rate-limit message. A phase error judged a
  rate limit, and a phase error with no judgment, are read as before. The
  fallbacks (the run's error, the first phase error, the failed result's
  message, the failure event's reason) are unchanged.
- `components/workflow/test/ai/miniforge/workflow/dag_resilience_failover_test.clj`:
  two cases in `test-extract-sub-workflow-error-from-phase-results`, with a
  `judged-phase` factory and the run's redirect error built from its message
  key. A verify error judged not a rate limit, naming
  `rate-limit-retry-test`, gives the run's error, and the DAG result built
  from it is not a rate-limit error. An implement error judged a rate limit
  is still preferred over the run's error.

## Strata affected

- `ai.miniforge.workflow.runner-failure-source`: one Layer 0 function; still
  3 layers.
- `ai.miniforge.workflow.dag-task-execution`: the new selection lives in
  `runner-failure-source`, so this file gains no same-file definition and
  stays at 3 layers.

## Known remainder

When the run records no error of its own, the fallback is the first phase
error, and the DAG still classifies that message by its text. A verify that
ends on a terminal verdict, such as a timeout whose message is the test
output, can still be read as a rate limit if its output mentions one. Closing
that needs `rate-limit-error?` to honour the phase's judgment, and
`dag_resilience.clj` is over the stratum budget on main: 4 layer headings,
6 layers after `--fix`. That change needs the namespace split first.

## Testing Plan

- New cases fail on main: the verify summary is returned and
  `rate-limit-error?` reads it as a rate limit (2 failures). Both pass with
  the fix.
- Mutation: leaving out every judged phase error (`some?` for `false?`)
  fails the "judged a rate limit" case.
- `dag-resilience-detection-test`, `dag-task-execution-test`,
  `dag-orchestrator-test`, `dag-resilience-failover-test` pass.
- clj-kondo clean; stratum-lint clean, and `--fix` leaves all three changed
  Clojure files unchanged.

## Deployment Plan

No configuration or migration. The change affects how a failed DAG task is
classified and reported.

## Related Issues/PRs

- Finding 34 from the Linux dogfood loop. The verify half
  (`leave-verify` reading counted failures as a rate limit) was fixed in
  #2628. This is the DAG half.

## Checklist

- [x] Regression test fails on main and passes with the fix
- [x] Mutation check on the judged-rate-limit path
- [x] clj-kondo and stratum-lint clean
- [x] Known remainder documented
