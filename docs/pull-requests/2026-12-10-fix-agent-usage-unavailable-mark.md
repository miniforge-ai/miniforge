<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): planner and tester metrics keep the usage-unavailable mark

## Overview

A response whose usage the provider did not report carries
`:usage-unavailable? true` once `result-boundary` normalizes it. The
implementer and the reviewer keep that mark in their metrics. The planner
and the tester dropped it, so a call cut off before usage arrived reported
a measured token count. This PR carries the mark into both roles' metrics.

## Motivation

Issue #2746. Metrics without the mark read as a measurement when they are
a lower bound. The run summary is not affected: since #2591 it reads the
client usage ledger, which marks unknown usage itself.

## Layer

Application: the agent component's planner and tester response paths.

## Changes in Detail

1. `planner.clj`: `create-planner`'s result marks its metrics when either
   session reported no usage: the first turn, or the recovery turn that
   asks for a missing plan submission. Tokens are summed across both, so
   either one makes the total a lower bound.
2. `tester/artifact.clj`: `test-artifact-metrics` takes the normalized
   result instead of its tokens and cost. It adds `:usage-unavailable?
   true` when the result carries the mark.
3. `tester.clj`: the success path passes the normalized result.

## Testing Plan

1. `usage_unavailable_marker_test.clj` gains a test per role.
   1. A planner first turn that reported no usage gives metrics with
      `:usage-unavailable? true`. So does a recovery turn that reported
      none after a first turn that reported 10 tokens. A turn that
      reported 40 tokens gives `:tokens 40` and no mark.
   2. For the tester, a call that reported no usage gives the mark, and
      one that reported 40 tokens gives `:tokens 40` and no mark.
2. Revert checks, each run once against that test namespace, all caught:
   the planner's mark removed; the planner reading the first turn only;
   the tester's mark removed.
3. The agent suite passes (644 tests, 3141 assertions).

## Deployment Plan

No configuration or data change. Metrics consumers that already read the
mark from the implementer and reviewer now see it from these two roles.

## Related Issues/PRs

1. Closes #2746.
2. Follow-up from #2378.
3. Needed the planner and tester splits, #2773 and #2771, because the
   stratum gate refused edits to the unsplit files.

## Checklist

- [x] Planner metrics keep the mark
- [x] Tester metrics keep the mark
- [x] A test per role
