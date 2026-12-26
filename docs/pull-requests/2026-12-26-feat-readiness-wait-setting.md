<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# feat(job-runner-environment): a caller sets the readiness wait

**Branch:** `feat/readiness-wait-setting`
**Base:** `main`

## Overview

`environment-runner` and `resume-placement!` take an optional
`:readiness-wait-ms` and pass it to every hosted authority they build. The
component's tests set it to 30000 and wait up to 60000 ms for work to finish.

## Motivation

`worker-model/hosted-authority` has taken a `:readiness-wait-ms` since #3420,
but `job-runner-environment` could not pass one on. Its `Options` map is closed
and had no such key, so its readiness probe always got 1000 ms.
`environment-runner` asks the probe once and returns an anomaly in place of a
runner when no answer comes in time.

On a host that runs other test suites the ledger writes take longer. On
2026-12-25 a Miniforge run verified the same tree twice. The first pass was
green. The second had 29 failures and errors in this component's tests, and 21
of them came from this wait. 3 more came from tests that gave a run 10000 ms to
finish. On 2026-12-26 another run failed on a wait of 5000 ms.

## Changes in Detail

| File | Change |
|------|--------|
| `worker_model/interface.clj` | Exports the schema of the wait as `ReadinessWaitMs`. |
| `job_runner_environment/interface.clj` | `Options` has the optional `:readiness-wait-ms`. The four places that build an authority call one function, `authority-on`. It leaves an absent wait out, because a nil would replace the default of `hosted-authority`. |
| `fixture.clj` (test) | `authority-options` picks the options of an authority. `readiness-wait-ms` is 30000 and `deref-wait-ms` 60000. |
| The component's other tests | They use `authority-options`. Each `deref` that waited 10000 ms or less waits `deref-wait-ms`. |
| `work/done/readiness-probe-wait-setting.spec.edn` | The spec of this change. |

A caller that does not pass the setting sees no change.

The first version of this change came from a Miniforge run of that spec. The run
ended without a PR after five redirects. Its last verify failed in two tests that
this change does not affect. One hit the first wait listed below, and the other
probably the second. From its work this PR keeps the option, the schema and most of the
test edits. The shared function and the two new tests were written afterwards.

## Known limits

Two fixed waits can still fail this component's tests on a busy host:

1. `test-environment-runner-conforms` runs the job runner's conformance checks,
   which wait 10000 ms for a run. A separate change will let a caller set that.
2. `cleanup.clj` retries a busy credential withdrawal for 1000 ms. After that
   `recover-placement!` returns false.

## Testing Plan

1. `placement_test`: `environment-runner` refuses a wait of 0, 60001, a string
   and nil with its invalid-options anomaly.
2. `recovery_test`: the two authorities of `resume-placement!` and the two of
   `environment-runner` get the caller's wait. Without one, their options have
   no such key. The test uses stand-ins for the authority and the worker, so it
   needs no ledger writes.
3. Seven deliberate breakages of the setting each fail one of these two tests:
   the key not selected, a nil passed when it is absent, the option missing from
   `Options`, a schema of any integer or of anything, and either authority built
   without it.
4. Under Babashka, on a host that ran other suites: the handoff tests pass (10
   tests, 69 assertions), and so do the successor tests (4 and 73), the
   cancellation fence tests (10 and 187), the 25 existing recovery tests (340
   assertions) and the new one (6).
5. In `placement_test`, `test-environment-runner-conforms` fails there. It fails
   on `main` too, on the wait of the first known limit. The other 17 tests of
   that file pass.
6. CI runs all of them on the JVM.

## Deployment Plan

No deployment steps. The setting is optional.

## Related Issues/PRs

- #3420 added the setting to `worker-model`.

## Checklist

- [x] Behavior without the setting is unchanged
- [x] New behavior has tests
- [x] Docstrings name the setting and where its default is
- [x] Standards checked against the diff
