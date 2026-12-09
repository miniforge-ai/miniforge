<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): a failed DAG task reports its failed phase's result error

## Overview

When a DAG task's sub-workflow fails, `dag-task-execution/extract-sub-workflow-error`
picks the task's failure message: a rate-limit message if one is found, then
the run's first execution error, then the first `[:error :message]` among
the phase results, then "Sub-workflow failed". The release phase reports an executor failure
only in its result (`[:result :error]`, a `response/failure` with the
executor's errors under `:data :errors`) and sets no phase `:error`. A task
that failed in release therefore reported "Sub-workflow failed", which names
neither the phase nor the cause.

The extractor now falls back, before the default, to the result error
message of a failed phase (`phase/failed?`). A release executor failure
reports "Release phase failed".

## Motivation

In the Linux dogfood loop, runs 14 and 22 each had a task approved by
review that then failed release on the GitHub CLI's auth check. In both
run errors that task's message was "Sub-workflow failed". The cause was only in the sub-workflow's `workflow/phase-completed`
event for release, under `:phase/error`, which the runner fills from
`[:result :error]` (`runner-phase-event/error-info`).

## Changes in Detail

1. `workflow/dag_task_execution.clj`, `extract-sub-workflow-error`: a new
   fallback, after the first phase `[:error :message]`, takes
   `runner-failure-source/failed-result-message`: the first non-empty
   string at `[:result :error :message]` among the phase results
   `phase/failed?` accepts. A run execution error or a phase's own `:error`
   still comes first, so a task whose sub-workflow records either reports
   it as before. The helper lives in `runner-failure-source`, which selects
   the runner's failure diagnostics, because a helper inside
   `dag_task_execution.clj` would give that file a fourth layer (SL003)
   under the pre-commit stratum autofix.
2. The result's `:data` is not added to the message. `dag-resilience/rate-limit-error?`
   reads this message for rate limits, so a tool's output there, such as a
   GitHub API "rate limit exceeded" from `gh`, would read as a model rate
   limit and pause the DAG or switch backends. The extractor's own
   rate-limit scan is unchanged and does not read the new fallback; the
   fallback's text, when it is the message, reaches `rate-limit-error?`
   as every task message does.
3. The default "Sub-workflow failed" moves to the workflow `en-US` catalog
   as `:dag/sub-workflow-failed` (dewey 050, localization); its text is
   unchanged.
4. `dag_resilience_failover_test.clj`: new Layer 0 factories
   `sub-workflow-result` and `phase-result` build the extractor's input,
   and its test moves to Layer 1 to use them (dewey 400). New cases: a
   release-shaped failure (a `response/failure` with an executor error
   under `:data :errors`, phase `:status :failed`, no phase `:error`)
   reports "Release phase failed", not the executor's text; a phase's own
   `:error` is preferred to its result's. The default case now asserts the
   catalog text. The two what-comments in `extract-sub-workflow-error`'s
   body are removed; its docstring already says rate-limit messages come
   first.

### Scope

The response interface exports no accessor for one response's error
message, so `failed-result-message` reads `[:result :error :message]`
directly;
`runner-phase-event/error-info` and `review/attach-reviewer-error-anomaly`
read the same result error (a gap under dewey 003, result handling). The failure check uses
`phase/failed?`.

A phase that fails only on a gate, with a successful result and no phase
`:error`, still reports "Sub-workflow failed": the gate's reasons are in
`:phase/gate-errors`, which this change does not read. Release itself does
not change: the cause stays in its result's `:data :errors` and in the
`workflow/phase-completed` event.

## Testing Plan

1. Against main's sources (9da052447), `dag-resilience-failover-test`: 9
   tests, 22 assertions, 2 failures: the release-shaped case returns
   "Sub-workflow failed", and the default case fails because main's
   catalog has no `:dag/sub-workflow-failed` key. The ordering case passes
   on main; it guards existing behavior.
2. With the change, `dag-resilience-failover-test`,
   `dag-task-execution-test`, `dag-orchestrator-test`, `dag-finalize-test`,
   `dag-resilience-detection-test`, `-execution-test` and `-resume-test`,
   and `runner-failure-source`'s consumers' tests `failure-attempt-test`
   and `runner-failure-event-test`: 82 tests, 280 assertions, 0 failures.
3. `stratum-lint --fix` leaves the three changed Clojure files unchanged
   and the plain pass reports nothing; clj-kondo reports no errors or
   warnings.

## Deployment Plan

No migration. A DAG task whose sub-workflow records no run or phase error
message now reports a failed phase's result error message, when one has
it, instead of "Sub-workflow failed": for a release executor failure,
"Release phase failed". A task whose sub-workflow records a run or phase
error message reports the same message as before.

## Related Issues/PRs

Found by the Linux dogfood loop (runs 14 and 22, release on the GitHub CLI
auth check). The run error lists each failed task's message since
miniforge-ai/miniforge#2645.

## Checklist

- [x] Regression test fails on the previous code
- [x] Adversarial review and pinned-standards check
