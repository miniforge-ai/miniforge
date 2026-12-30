<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(verify): default test ceiling 60 minutes, from measured suite times

## Overview

Verify stops a task's tests after `default-test-timeout-ms` when neither the
spec nor the phase config sets a limit. That default was 30 minutes. A full
`bb test` of every project takes about 29 minutes on its own. So when a task's
change made verify run every project, verify cut tests that were still
passing. The default is now 60 minutes.

## Motivation

The ceiling exists to end a hung test process. The data shows it ending slow
ones instead:

- The dogfood event logs hold 11 verify test timeouts in the week to
  2026-12-30. Each one traced was a suite still running, not a hung process.
- One task's commit was cut at 30 minutes in both of its verify rounds. Run
  alone with the same settings, it passed `bb test` of all six projects in
  1715 s (28.6 minutes). Beside the agents of a running workflow it takes
  longer.
- Holding stdin open, which the old docstring named as a cause of hangs, did
  not make that suite hang.
- Five specs that run the full suite already set `:spec/test-timeout-ms` to
  two hours.

60 minutes is about twice the measured time alone. It still ends a hung test
process within the hour. `verify-test` now pins the default at 60 minutes, so
a change back to 30 fails it.

The cost: a verify that does time out now takes up to an hour before it fails.
The one test slot stays taken for that hour too.

## Changes in Detail

| File | Change |
|------|--------|
| `components/phase-software-factory/src/ai/miniforge/phase_software_factory/verify.clj` | `default-test-timeout-ms` is 60 minutes; its docstring gives the measured time it is sized from |
| `components/phase-software-factory/test/ai/miniforge/phase_software_factory/verify_test.clj` | Pins the default at exactly 60 minutes. The old checks, positive and at most one hour, also passed with 30 |
| `components/phase-software-factory/test/ai/miniforge/phase_software_factory/verify_test_run_slot_test.clj` | A test description no longer calls the default 30 minutes |
| `docs/pull-requests/2026-12-30-claude-verify-test-ceiling-from-data.md` | This doc |

## Testing Plan

- [x] `verify-test` and `verify-test-run-slot-test`: 30 tests, 87 assertions,
  0 failures.
- [x] With the default set back to 30 minutes, the new test fails:
  `(not (= 3600000 1800000))`.
- [x] The six other verify test namespaces, run before the test change with the
  same source: 51 tests, 797 assertions, 0 failures.
- [x] clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files`: no findings.
  cljfmt: no changes.

## Deployment Plan

None. A spec or phase config that sets its own limit keeps it.

## Related Issues/PRs

`docs/pull-requests/2026-12-11-claude-reviewer-time-limit-from-telemetry.md`
and `docs/pull-requests/2026-12-23-claude-planner-time-limit-from-telemetry.md`
sized the reviewer's and planner's time limits from telemetry the same way.

## Checklist

- [x] Default sized from measured suite times
- [x] Spec and phase-config overrides unchanged
- [x] Test pins the 60-minute default
