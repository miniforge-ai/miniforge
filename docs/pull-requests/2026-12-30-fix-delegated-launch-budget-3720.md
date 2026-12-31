<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(control-plane): budget delegated launch for four record operations

## Overview

Give delegated starts one fixed deadline for all four record operations.
The change is based on `main` and has no prerequisite PRs.

## Motivation

The child launcher checks one child snapshot and reads the live parent before publication,
after retaining the receipt and inside the claimed handoff. Each operation starts a worker.
One worker's time allowance can expire during the last check, even when submission succeeds.

## Changes in detail

Only the trusted child launcher selects four operations. The Class 1 interfaces
in execution-grant and file-durability accept counts from one to four.
A single monotonic deadline covers queueing, claim and the reply.
At current settings it allows 4 × (10 + 5 + 1) seconds for a child and 16 seconds by default.
Each worker keeps its original limits. Requests cannot select the count.

Raising per-worker timeouts would also extend waits for ordinary starts and stop operations.
The sender can stay occupied longer, so another queued turn may expire. An admitted callback
still leaves exclusion before the controller returns. No provider response is awaited.

## Testing plan

With the production launcher, test custody and a controlled ticket clock, the 18-second
case changed from `:uncertain` to submitted. At 65 seconds both versions returned
`:uncertain`. Each case used a fresh child and submitted once. CI logs lack per-ticket
timing, so they cannot prove which event interrupted the original wait.

Run the authority shard with its normal clock. Check ordinary starts, invalid counts,
owner mismatch, stops, withdrawal before claim and uncertainty after claim.

## Deployment plan

Deploy or revert the change as a unit. No stored data changes. Reconcile any uncertain
submission against the exact effect. A start receipt alone cannot authorize replay.

## Related issues and PRs

[Issue #3720](https://github.com/miniforge-ai/miniforge/issues/3720) and
[issue #3740](https://github.com/miniforge-ai/miniforge/issues/3740) report the same failure.
Keep all [parent checks from #3661](https://github.com/miniforge-ai/miniforge/pull/3661).

## Checklist

- [x] Verify the four reads and one submission through the child launcher.
- [x] Check Polylith, stratum lint and the focused Babashka suite (27 tests, 387 assertions).
- [ ] Confirm the full authority shard and current-head CI before merging.
