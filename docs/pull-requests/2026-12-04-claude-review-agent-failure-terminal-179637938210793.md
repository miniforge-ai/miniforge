<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(review): a reviewer that never ran fails review instead of redirecting

## Overview

When the reviewer agent returned an error and no review decision, the
review phase read it as a review that blocked nothing. The verdict was
`:approved`; the `:review-approved` gate then failed on "decision=nil",
and the workflow redirected to implement, which cannot fix a reviewer that
did not run. Such a review now fails with the new `:review/reviewer-failed`
verdict, an anomaly carrying the reviewer's own error, and the FSM routes
it as an infrastructure verdict: review is retried on the infra budget and
never redirected to implement.

## Motivation

In the Linux dogfood run of `work/spec-kanban-thrown-run.spec.edn`, the
reviewer could not start: its system prompt passed Linux's 128 KiB argv
limit ("Exec failed, error: 7 (Argument list too long)"; fixed for the
Claude CLI in #2616). `enter-review` caught the exception as
`(response/failure e)`. `compute-review-decision` saw no blocking
decision, so it chose `:approved`, and only the failed gate made the
phase fail. With a non-terminal verdict, the FSM followed `:on-fail` to
implement. The run went implement → verify (about 15 minutes of tests) →
review → the same launch failure, three times, each redirect spending the
workflow's redirect budget on unchanged code.

The reviewer's own no-verdict exits have the same shape.
`artifact/context-overflow-error-result` describes itself as an infra
failure "rather than a bogus code-review rejection", but its result also
carries no review decision, so it redirected to implement the same way.
`:reviewer/backend-timeout` was the one error the phase recognised.

Without a failing gate, the phase was `:completed`: `compute-phase-status`
looked only at a blocking decision and at gates.

## Changes in Detail

1. `review_convergence.clj`:
   1. `reviewer-failed?` (new): the result is an error
      (`response/error?`) and has no review decision.
   2. `compute-phase-status` fails the phase when the reviewer failed, as
      it does for a blocking decision or a failed gate.
   3. `compute-verdict` picks `:review/reviewer-failed` after
      `:review/backend-timeout`, which keeps priority, and before every
      work verdict. `verdicts` declares it.
2. `review.clj`: `attach-backend-timeout-anomaly` becomes
   `attach-reviewer-error-anomaly`, taking the anomaly category and the
   catalog fallback key. `apply-verdict` uses it for
   `:review/backend-timeout`, unchanged, and for `:review/reviewer-failed`
   with category `:anomalies.review/reviewer-failed`. Either anomaly's
   message is the reviewer's own error, so the run records "Argument list
   too long" rather than "decision=nil".
3. `messages/en-US.edn`: catalog text for `:review/reviewer-failed`, used
   when the error has no message.
4. `standard_guards_and_actions.clj`: `:review/reviewer-failed` joins
   `infrastructure-verdicts`. Review is retried on the infra budget, then
   the workflow fails; the redirect budget is not touched.

A reviewer result that carries a review decision is unchanged, whatever
its status. A backend timeout keeps its verdict and anomaly; it now also
fails the phase when no gate fails, since `reviewer-failed?` holds for it.

## Testing Plan

1. `review-reviewer-failure-test` (new):
   1. `reviewer-failed?` holds for a launch failure (`:success false`,
      the `response/failure` shape) and for a context overflow
      (`:status :error`), and not for a result with a decision or a
      non-error result.
   2. `compute-review-decision` gives both failures
      `:review/reviewer-failed` and phase `:failed`, also with no failed
      gate; a backend timeout keeps `:review/backend-timeout`.
   3. `verdicts` declares `:review/reviewer-failed`.
   4. `leave-review` on the launch failure: verdict
      `:review/reviewer-failed` in both slots, phase `:failed`, anomaly
      category `:anomalies.review/reviewer-failed` with the launch error
      as its message, and no repair handoff.
2. `fsm-test/review-phase-verdict-routes-fail-via-guarded-array-test`:
   `:review/reviewer-failed` retries review on the infra budget with the
   redirect count at 0, and fails the workflow once that budget is spent.
3. `standard-guards-and-actions-test`: the pinned terminal set and
   `verdict-class` include `:review/reviewer-failed` as `:infrastructure`.
4. On main the new assertions fail: verdict `:approved`, phase
   `:completed` with no failing gate, no anomaly, and the FSM redirects to
   implement.
5. All phase-software-factory and workflow test namespaces on the
   workspace dev classpath: 1431 tests, 5316 assertions. The one failure,
   `run-owner-lock-test/an-unreadable-owners-directory-is-not-no-owner-test`,
   came from running as root, which can read a directory without read
   permission; that namespace passes with the DAC override capabilities
   dropped.

## Deployment Plan

No migration. A run whose reviewer errors before producing a review now
retries review and then fails with the reviewer's error, instead of
redirecting to implement until `max-redirects-exceeded`.

## Related Issues/PRs

1. #2616 fixed the launch failure for the Claude CLI and left this
   handling for its own change.
2. Found by the Linux dogfood loop running
   `work/spec-kanban-thrown-run.spec.edn`.

## Notes

1. `review.clj` (5 layers) and `review_convergence.clj` (4) exceed the
   layer budget on main (SL003). The commit uses
   `MINIFORGE_STRATUM_BUDGET_MODE=warn` and adds no layer.
2. The pre-commit stratum autofix regrouped
   `standard_guards_and_actions.clj` and its test under Layer headings
   and annotated their strata. Compared form by form with main, the only
   changed forms are `infrastructure-verdicts` and the two tests that
   pin it; the rest only moved. That regrouping put the change past the
   commit budget, so it is two commits: the FSM's verdict class first,
   then the review phase that produces the verdict.

## Checklist

- [x] Regression tests fail on the previous code
- [x] Adversarial review and pinned-standards check
- [ ] Copilot threads answered and resolved, CI green
- [ ] Merged
