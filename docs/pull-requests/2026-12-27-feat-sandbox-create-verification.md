<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Confirm local orders verification in the journal

## Overview

Record the verification of a new orders environment.
Let the local client check the completed create against its event history.

## Motivation

The controller can lose the acknowledgment of a write. After restart
it must confirm the original result and refuse a different attempt.
A client can also receive a stale snapshot while replaying events.

## Changes in Detail

The API surface class 1 writer checks the four events through acquisition.
It records the start of verification, the verifier and evidence references,
and the final state. Failed and unrun checks both lead to failure.

The API surface class 1 reader checks the authenticated API surface class 2
snapshot and event page together. It requires a matching cursor, a complete
history for the initial create and a passing orders observation.

## Testing Plan

Change the admission, attempt, target, verifier or evidence. Retry a write
after a lost response. Check out-of-order calls and timestamps.
Replay incomplete, conflicting and valid histories against the snapshot.

## Deployment Plan

Keep the operation under the local service lock. Validate the evidence
independently before submitting a result. Withhold access on uncertainty.
Clients still need current authorization and a valid lease.
On rollback, stop the writer and preserve all seven records.

## Related Issues/PRs

- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Acquisition](https://github.com/miniforge-ai/miniforge/pull/3572)

## Checklist

- [x] Keep the journal separate from evidence collection.
- [x] Preserve the original receipt on exact retries.
