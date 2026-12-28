<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Record a create request once

## Overview

Record the first authorized standalone create observation before dispatch and confirm the same request on retry.

## Motivation

If the acknowledgement is lost, a new timestamp changes the event digest. Reapplying the initial display state
can also undo a later transition. A retry must preserve both the first observation and the current projection.

## Changes in Detail

API surface class 1 accepts trusted admission facts and service time. Use the initial recording instant for
both timestamps on the first event. Reconstruct that same event from the preserved request time on retry.
Use position one and the existing signed ledger so only an exact duplicate can match a prior event.
A retained digest still detects conflicts after the payload expires.

## Testing Plan

Check malformed inputs, recording outage, retry with a later clock, conflicting policy, a later decision and
whole-prefix expiry. Exercise CLI retry after a lost response. Run Polylith and the full suite.

## Deployment Plan

The trusted service must authorize the operation and hold its transition fence. Retain the original facts,
including a unique event ID, across restarts. Recheck current authority before delivery and dispatch.
Treat an unavailable recording as a failed operation and block dispatch. A confirmed revision alone never
authorizes an effect. No listener starts. Preserve the same ledgers and signing custody on rollback.

## Related Issues/PRs

- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Operation ledger](https://github.com/miniforge-ai/miniforge/pull/3492)

## Checklist

- [x] Keep Sandbox observations separate from workflow events.
- [x] Keep the existing ledger and wire formats.
