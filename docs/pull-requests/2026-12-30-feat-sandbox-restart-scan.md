<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Find admitted operations after restart

## Overview

Let the private local service rediscover published create IDs for one
tenant after losing its in-memory queue. The scan returns no session,
grant, request or launch decision.

## Motivation

The service can stop after accepting a request. A disconnected caller
may never retry. Control and cleanup still need to locate the original
operation, including after the caller loses access.

## Changes in Detail

Read the protected admission ledger through its pinned generation.
Order the tenant's reverse references by UUID text. For each returned
ID, confirm the first revision of both the lookup and the immutable
request. Verify the tenant, caller, request key, operation and checksum.
Withhold the page if either record cannot be confirmed.

## Testing Plan

Reopen between pages. Cover another tenant, an unpublished request,
an index pointing at a different operation, revised rows, mismatched
confirmation, unavailable storage and a replaced ledger. Check that
replaying the scan preserves all rows.

## Deployment Plan

Use only during local startup under the installation lock. Pause
admission writes for the entire scan. Set a positive page size and
start with a nil cursor. Pass each returned `:after` to the next
call. Stop on a missing cursor or fail startup on an anomaly.
Each page lists the full local ledger. Limit the installation size
accordingly. Repeat from the beginning after interruption.

Reconcile each ID against the live journal and current authority.
The list includes terminal work. Never launch from the scan alone.
An incomplete publication still requires the same client intent.
On rollback retain the ledger and resume by known operation ID.

## Related Issues/PRs

Part of [the local lifecycle](https://github.com/miniforge-ai/miniforge/issues/3167).

## Checklist

- [x] Keep the scan internal and tenant scoped.
- [x] Confirm both records before returning an ID.
- [x] Preserve service and cleanup authorization checks.
