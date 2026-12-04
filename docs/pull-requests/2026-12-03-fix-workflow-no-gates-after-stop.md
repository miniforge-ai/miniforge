<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): no gates run on a phase a stop cut short

## Overview

When a cancel stops a run while a phase runs, the phase returns an error.
The workflow then ran the phase's gates on that error result anyway. Gates
can only add failures to a phase result, so this was work after the
cancel was applied. Some gates call an LLM. Now the gates are skipped when
the run is stopped and the phase's own result is an error.

## Motivation

Found in the issue 2377 acceptance rerun on the Codex backend. The cancel
was applied at 01:47:35.99Z. All six implement gates (`syntax` through
`stale-references`) then ran and published `gate/started` and
`gate/passed` events between 01:47:36.39Z and 01:47:37.00Z.

## Changes in Detail

1. `execution-transition/stopped-with-failed-result?`: true when the run's
   control state is stopped and the phase's `:result` is an error.
2. `apply-gate-validation` returns the phase result unchanged in that case,
   as it already does for a phase whose work was already done.

Gates still run in every other case, so the fail-closed rule holds:

1. When the run is not stopped, a failed phase still gets its gate errors
   for the repair loop.
2. When the run is stopped but the phase did not fail, gates still run.
   A missing artifact still fails them.

The stop path after the gates is unchanged. `stop-aware-event` turns the
phase failure into `:cancel`, and the run ends `:cancelled`.

## Testing Plan

1. New test in `cancelled_disposition_test.clj` covers three cases. A
   stopped run with a failed phase result returns it unchanged. A running
   run with the same result still gets gate errors. A stopped run whose
   phase did not fail still gets gate errors.
2. Mutation check: without the new condition, the first assertion fails
   (the gates add `:phase/status :failed` and gate errors).
3. `cancelled-disposition-test` and `phase-transitions-test` under the
   shared JVM lock: 27 tests, 86 assertions, 0 failures.

## Deployment Plan

None.

## Related Issues/PRs

1. Refs #2377 (gap 2 of the rerun on c93b2df43, reproduced on ed0986fe7).

## Checklist

- [x] Gates skipped only when stopped and the phase failed
- [x] Fail-closed behavior kept in every other case
- [x] Test with a mutation check
