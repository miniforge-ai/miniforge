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

The runner's per-phase rate-limit check had the same misreading, on any run:
after implement passed, it read verify's last summary and failed the run as
rate-limited. It now reads the error of the phase that ran.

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
failing or erroring tests, has test output, or did not end in an error. That
judgment was not used here. Implement's judgment is not taken: implement sets
it false whenever its own matcher misses, and that matcher misses wordings,
such as "You hit your limit", that the runner's and the DAG's matchers read.

After each phase, `runner-phase-step/execute-phase` checks a phase error for
rate-limit text and, on a match, fails the run with a `:rate-limited` error.
It read the error of the phase the step moved to, not of the phase that ran.
When implement passes, the step moves to verify, whose entry in
`:execution/phase-results` is still its last attempt's. A failing test named
`rate-limit-retry-test` there failed the run as rate-limited.

## Layer

Application (workflow component: DAG task result translation).

## Changes in Detail

- `components/workflow/src/ai/miniforge/workflow/runner_failure_source.clj`:
  new `rate-limit-message` (Layer 0). Given a phase name and its phase map,
  it returns the phase's non-empty error message, or nil for verify's error
  when verify judged it not a rate limit (`:rate-limited? false`). New
  `rate-limit-candidates` (Layer 1) applies it to each entry of
  `:execution/phase-results`.
- `components/workflow/src/ai/miniforge/workflow/dag_task_execution.clj`:
  `extract-sub-workflow-error` searches the run's error and
  `rate-limit-candidates` for a rate-limit message. Every other phase error
  is read as before. The fallbacks (the run's error, the first phase error,
  the failed result's message, the failure event's reason) are unchanged.
- `components/workflow/src/ai/miniforge/workflow/runner_phase_step.clj`:
  `execute-phase` reads `rate-limit-message` for the phase that ran (the
  current phase of the context the step started from), not for the phase the
  step moved to.
- `components/workflow/test/ai/miniforge/workflow/rate_limit_judgment_fixtures.clj`
  (new): the `judged-phase` factory and the three messages both test files
  use. Verify's summary is written out from its catalog, which is another
  brick's; the limit wordings come from outside miniforge.
- `components/workflow/test/ai/miniforge/workflow/dag_resilience_failover_test.clj`:
  three cases in `test-extract-sub-workflow-error-from-phase-results`, with
  the run's redirect error built from its message key. A verify error judged not a rate limit, naming
  `rate-limit-retry-test`, gives the run's error, and the DAG result built
  from it is not a rate-limit error. An implement error judged a rate limit
  is still preferred over the run's error, and so is "You hit your limit"
  that implement judged not one; the DAG reads it as a rate limit.
- `components/workflow/test/ai/miniforge/workflow/runner_vocabulary_test.clj`:
  `test-phase-policy-reads-the-error-of-the-phase-that-ran`, five cases over
  `execute-phase` with a stubbed step. Implement passes with verify's summary
  in its entry; verify fails with its summary and is sent back to implement;
  both leave the run running. Verify's own rate limit, verify's "You hit your
  limit" that its matcher missed, and implement's "You hit your limit" that
  implement judged not one each fail the run as rate-limited.

## Behaviour change

A verify that ends in an error whose text the runner reads as a rate limit,
but that verify's own matcher missed (so verify sends the task back to
implement), now fails the run as rate-limited at verify's step. Before, the
runner read implement's last entry at that step and missed it. It then read
verify's error after the next implement passed, and failed the run as
rate-limited one implement round later. Verify's counted failures and errors,
its test output, and gate-only failures all set the judgment false, so this
covers only an error outside any test, such as a provider's reply.

## Strata affected

- `ai.miniforge.workflow.runner-failure-source`: one Layer 0 and one Layer 1
  function; still 3 layers.
- `ai.miniforge.workflow.dag-task-execution`: the new selection lives in
  `runner-failure-source`, so this file gains no same-file definition and
  stays at 3 layers.
- `ai.miniforge.workflow.runner-phase-step`: no new definition; still
  3 layers.

## Known remainder

When the run records no error of its own, the fallback is the first phase
error, and the DAG still classifies that message by its text. A verify that
ends on a terminal verdict, such as a timeout whose message is the test
output, can still be read as a rate limit if its output mentions one. Closing
that needs `rate-limit-error?` to honour the phase's judgment, and
`dag_resilience.clj` is over the stratum budget on main: 4 layer headings,
6 layers after `--fix`. That change needs the namespace split first.

## Testing Plan

- On main, 4 assertions fail; all pass with the fix:
  - the DAG's verify-summary case: the summary is returned, and
    `rate-limit-error?` reads it as a rate limit (2 failures);
  - the runner's "implement passed" case: the run fails as rate-limited;
  - the runner's "matcher missed" case: the run keeps running.
- Mutations, each run against both test namespaces:
  - the runner reading the phase the step moved to fails the runner's
    "matcher missed" case;
  - not honouring verify's judgment fails a runner case and both DAG
    assertions for the verify summary;
  - honouring every phase's `false` fails the runner's and the DAG's
    implement "You hit your limit" cases;
  - never reading verify's error fails both runner cases where verify's
    error is a rate limit.
- The workflow component's `runner-*`, `dag-*`, `execution-*`, `failure-*`,
  `phase-*`, `workflow-failure-*` and `run7-*` test namespaces pass:
  59 namespaces, 401 tests, 1316 assertions.
- clj-kondo clean; stratum-lint clean, and `--fix` leaves all six changed
  Clojure files unchanged.

## Deployment Plan

No configuration or migration. The change affects how a failed DAG task is
classified and reported, and which phase error the runner checks for a rate
limit after each phase.

## Related Issues/PRs

- Finding 34 from the Linux dogfood loop. The verify half
  (`leave-verify` reading counted failures as a rate limit) was fixed in
  #2628. This is the DAG half.

## Checklist

- [x] Regression test fails on main and passes with the fix
- [x] Mutation checks on phase selection and on each judgment rule
- [x] clj-kondo and stratum-lint clean
- [x] Known remainder documented
