<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): read a rate limit only from a phase the machine runs again

## Overview

After each phase step, `runner-phase-step/execute-phase` reads an error
message from `:execution/phase-results`. When the message names a rate
limit, it fails the run with a `:rate-limited` error. It read the entry of
the current phase after the step's transition. Once the machine has moved
on, that entry is not this step's result. After implement succeeds, it is
the verify result from the round before. A verify failure that listed a
test named `check-http-status-429-returns-rate-limited` was read as a
provider rate limit. The task's sub-workflow failed, and the DAG paused
with "Rate limited. No failover backends configured".

The runner now reads the message only while the machine is still on the
phase that ran and so runs it again: an in-place retry, or a self-targeting
repair or infra retry. That is the case the check exists for, such as a 529
in mid-implement that would otherwise fall through to backoff.

## Motivation

The Linux dogfood loop's `pr-comment-monitoring` run lost task A2 this way.
Verify failed at 22:52Z with 9 test failures and 1 error, among them the
task's own tests for mapping HTTP 429 to `:rate-limited`, and the machine
redirected to implement. Implement succeeded at 23:07:47Z. At 23:07:50Z the
sub-workflow failed with `{:type :rate-limited, :message "Tests failed: 9
failure(s), 1 error(s) Failing: ..., check-http-status-429-returns-rate-limited
(+5 more)"}`. The DAG then paused the run. A2 had used 5 of its 5
redirects, but its next verify and review could still have passed.

The stored verify result carries `:rate-limited? false`: verify itself does
not read counted test failures as a rate limit.

## Changes in Detail

1. `runner_phase_step.clj`:
   1. New Layer 0 `rerun-phase-error-message` returns the error message of
      the phase the pre-step context was on when the stepped context is
      still on it, and nil otherwise.
   2. `execute-phase` reads its rate-limit message through it. Its
      docstring states the rule.
   3. The `""` default is gone: `rate-limited?` already reads nil as no
      rate limit (`(str nil)`).
2. `runner_vocabulary_test.clj`: new test
   `phase-policy-reads-no-rate-limit-once-the-machine-moves-on`, with
   factory `moved-on-context`. Implement moves on to verify, whose stored
   result names the 429 test; and verify fails with that message and
   redirects to implement. Both stay `:running`, run the health check, and
   record no error. The existing test still pins the in-place case: a
   `"HTTP 429 rate limit"` message on the phase the machine stays on fails
   the run as `:rate-limited`.

### Behavior changes

1. A step after which the machine left the phase no longer reads a rate
   limit. Before, it read the current phase's entry: an earlier round's
   result after a move or redirect, and no entry after a terminal failure,
   where the current phase is nil. The only classifications removed are
   reads of a result this step did not produce.
2. While the machine stays on the phase, the same entry is read as before.

### Alternatives considered

1. Reading the result of the phase that ran (the pre-step context's
   current phase) in every case. That reads verify's own failing-test
   message on the redirect step, which would have stopped A2 at 22:52Z
   instead of 23:07Z. The new test's redirect case fails under it.
2. Deferring to the phase's own `:rate-limited?` flag. Verify sets it false
   for counted test failures. Implement sets it from its own pattern, which
   does not match "usage limit reached"; the runner's patterns do
   (`:provider-throttle-text`). A false flag from implement would suppress
   a provider limit the runner catches today.

### Not in this PR

`dag-task-execution/extract-sub-workflow-error` prefers any phase result's
error message that matches rate-limit text, and
`dag-resilience/rate-limit-error?` reads the message it returns. A task
that fails for another reason while such a verify result is in its phase
results is still reported as rate-limited, and the DAG pauses instead of
failing the task. Fixing that needs a typed signal from the sub-workflow,
not text; it is left for a separate change.

## Testing Plan

Run with `clojure -M:dev:test` and a `clojure.test/run-tests` script over
the named namespaces.

1. `runner-vocabulary-test` and `runner-iteration-test`: 22 tests, 55
   assertions, 0 failures.
2. With `runner_phase_step.clj` from main, the new test fails 3 assertions
   on the moved-on case, and the error it records is the run's:
   `{:type :rate-limited, :message "Tests failed: 9 failure(s) Failing:
   check-http-status-429-returns-rate-limited"}`.
3. Mutant (alternative 1, the pre-step phase read unconditionally): the
   redirect case fails 3 assertions.
4. 25 workflow test namespaces covering the runner, DAG, resilience, rate
   limits and the FSM: 274 tests, 947 assertions, 0 failures.
5. `clj-kondo --lint` on both files: 0 errors, 0 warnings. Stratum lint
   passes, and `--fix` leaves both files unchanged.

## Deployment Plan

No migration.

## Related Issues/PRs

Found by the Linux dogfood loop (`pr-comment-monitoring` run).

## Checklist

- [x] Regression test fails on the previous code
- [x] Adversarial review and pinned-standards check
