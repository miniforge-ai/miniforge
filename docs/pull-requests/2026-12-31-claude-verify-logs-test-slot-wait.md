<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(verify): log how long a task's verify waited for a test-run slot

## Overview

In a DAG run, each task's verify waits for a test-run slot before its tests
start. The phase time verify reports includes that wait, and nothing logged
it. A long verify could not be told apart from a slow test suite. Each
verify that has the run's slots now logs its wait when its tests start.

## Motivation

A dogfood run on this repository split into five tasks. Its verify rounds
took 25, 48, 72, 76 and 78 minutes, where a verify that runs alone on the
same host takes about 20. `[:workflow :max-concurrent-test-runs]` was 1, the
default, so the tasks' test runs queued for one permit. Each check of the
host during the run found one test JVM. The run log showed the verify
phase's total time and nothing about the queue.

`docs/configuration.md` tells an operator to raise the limit only on a host
with the memory for more. Without the wait, the operator cannot see what the
limit costs.

## Changes in Detail

| File | Change |
|------|--------|
| `components/phase-software-factory/src/ai/miniforge/phase_software_factory/verify.clj` | `after-slot-wait` logs `:verify/test-slot-waited` at info level to `:execution/logger`, then runs the tests. The entry holds the wait in `:verify/slot-wait-ms`, with the task's `:task/id` and `:execution/id`: a DAG run's tasks share one default logger. `enter-verify` hands it to `unless-run-ended` when the run has slots, with the time from just before the wait, so a cancel or deadline that stops the tests logs no wait |
| `components/phase-software-factory/resources/config/phase/messages/system.edn` | `:verify/test-slot-waited`, the log line's text |
| `components/phase-software-factory/test/ai/miniforge/phase_software_factory/verify_test_run_slot_test.clj` | A test that holds the only slot and moves its clock 45 seconds while verify waits. Verify must log that wait once, at info level, with its task and execution, and log nothing in a run with no slots. The cancel and passed-deadline tests check that a verify that runs no tests logs no wait |
| `docs/configuration.md` | The concurrent test runs section says verify's time includes the wait, and names the log entry |
| `docs/pull-requests/2026-12-31-claude-verify-logs-test-slot-wait.md` | This doc |

`with-test-run-slot` is unchanged, so its result and its tests are too. A
wait that the run's deadline or an interrupt ends runs no tests and logs no
wait, as before.

## Testing Plan

- [x] `verify-test-run-slot-test` and `verify-test`: 31 tests, 92
  assertions, 0 failures.
- [x] The new tests with main's `verify.clj`: 1 failure. Main logs no wait,
  so the test finds no entry where it expects one 45-second wait.
- [x] The new tests with the first version of this PR's `verify.clj`: 3
  failures. The cancel and passed-deadline tests find a wait entry for a
  verify that ran no tests. The wait test finds no task or execution id.
- [x] clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files`: no findings.
  cljfmt: no changes.

## Deployment Plan

None.

## Related Issues/PRs

The test-run slots came from #2653.

## Checklist

- [x] Tests ship with the change
- [x] Log text in the system catalog, which holds operator-facing text
- [x] No new layer in a changed file
