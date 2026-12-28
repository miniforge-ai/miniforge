<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Read and record one standalone operation

## Overview

Give the trusted local service a small boundary for appending a validated
observation, reading an operation or page and expiring a retained prefix.

## Motivation

A caller may lose the response to a request or come back with an expired
cursor. The service must authorize recovery before looking up the record.
Losing access during the read must withhold the complete result.

## Changes in Detail

- Check the caller and stream before opening storage. Authorize the
  assembled response, then recheck the scope before delivery.
- Confirm the pinned file ledger and the signature on the current state.
  Share a maintenance gate across all users of that directory.
- Bind the initial action and request time to the first requested event.
  Refuse time regressions and changes to those original fields. Continue
  to read the original minimal records.
- Require a complete display for new service writes. Check each event
  against the independent operation, producer and lease information.
  Preserve the high watermark when expiring retained events.

## Testing Plan

Use temporary file ledgers, synthetic events and in-memory signing custody.
Exercise revocation before open and during reads, malformed and foreign
cursors, replacement ledgers and keys, invalid timestamps, mismatched
events, expiry, replays and an unavailable gate. Verify the current
first-party reader independently. Run focused tests, Polylith, lint and
the stable-derived suite.

## Deployment Plan

API surface class 1 uses trusted Clojure ports and EDN. The N3 and N5
class 2 client contracts retain their versioned JSON representations.
The service owns a private absolute directory, a persistent signing key
and a semaphore with Integer/MAX_VALUE permits. Keep one gate per ledger.
Stop new work and permanently acquire every permit before maintenance.

Refresh authority on every request. Hold the authorization boundary through
delivery and the transition lock through writes. Enforce lifecycle ordering
and holds in the service. Hide unauthorized or missing records consistently
at the transport. On rollback, stop writes and preserve the ledger and key.
An older reader may refuse the extended display fields.

## Related Issues/PRs

- [Sandbox service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Replay](https://github.com/miniforge-ai/miniforge/pull/3483)

## Checklist

- [x] Preserve the opt-in project boundary and existing client contracts.
- [x] Confirm complete authorized responses and retain cursor recovery.
- [x] Keep service transport and provider qualification separate.
