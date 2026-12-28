<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# fix(worker-model): a caller sets how long the readiness probe may take

**Branch:** `fix/hosted-readiness-wait`
**Base:** `main`

## Overview

`hosted-authority` takes an optional `:readiness-wait-ms`: how long
`:placement-ready?` waits for the authority's ledgers to take a write. Without
it the wait is 1000 ms, as before.

## Motivation

The probe writes to the ledgers on its own thread, and its caller waited a fixed
1000 ms for the answer. `job-runner-environment/environment-runner` asks once and
returns an anomaly in place of a runner when no answer came in time.

On a host that runs other test suites the writes take longer. On 2026-12-25 a
Miniforge run verified the same tree twice. The first pass was green. The second
had 29 failures and errors in job-runner-environment's tests, and 21 of them came
from this wait. The tests could not raise it, because it was a literal.

## Changes in Detail

| File | Change |
|------|--------|
| `config/worker-model/readiness.edn` | New. The wait (1000 ms), the time a busy ledger is retried (750 ms) and the pause between retries (25 ms), with the values they had as literals. |
| `worker_model/readiness_settings.clj` | New. Reads that file once and validates it. A file that cannot be read or parsed gives an anomaly that says why, and invalid settings give one whose `:errors` name each bad key. |
| `worker_model/schema.clj` | The schemas of the settings and of the wait: 1 to 60000 ms. |
| `worker_model/placement_ledger.clj` | `bounded-probe` takes the wait as an argument. The retry reads its two numbers from the settings. |
| `worker_model/hosted.clj` | `Options` has the optional `:readiness-wait-ms`. With an invalid one, `hosted-authority` returns nil, as for any other invalid option. |
| `worker_model/interface.clj` | `hosted-authority` passes the wait, or the default, to the probe. It returns the anomaly when the shipped settings are invalid. Its body is now `composed-authority`, unchanged but for the wait. |
| `job_runner_environment/interface.clj` | `resume-placement!` passes that anomaly on. It took any non-nil answer for an authority. |

## Known limits

`environment-runner` does not pass the setting on yet, so job-runner-environment's
tests still wait 1000 ms. That is a separate change.

## Testing Plan

1. `placement_ledger_test`: a call with a short wait answers false sooner than
   the default wait. `hosted-authority` gives the probe the caller's wait, or
   the default when there is none. The shipped settings load, and an invalid
   one gives an anomaly that names its key and no authority. The two existing
   tests pass their own waits, so the one with an unanswered probe no longer
   takes two seconds.
2. `hosted_test`: 60000 is accepted. 0, 60001 and a string are refused.
3. `recovery_test`: `resume-placement!` returns the anomaly unchanged. With the
   old `when-let` it took the anomaly for an authority and threw.
4. Under Babashka, `placement_ledger_test` passes (5 tests, 29 assertions), and
   so does the changed test of `recovery_test` (47 assertions). `hosted_test`
   needs the JVM and was not run locally. CI runs all three.
5. Each of these fails a test: a fixed 1000 ms wait, in the probe or where
   `hosted-authority` makes it, a default that replaces the caller's wait or is
   not passed, a retry budget of 0, a read or parse failure that throws or
   passes as no settings, settings that are not validated, and an authority
   made with invalid ones.

## Deployment Plan

None.

## Checklist

- [x] Adversarial review of the full diff
- [x] Rules review against `standards/miniforge`
- [x] Tests added
