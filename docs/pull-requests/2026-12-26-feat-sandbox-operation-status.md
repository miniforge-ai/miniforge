<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(sandbox) — Report cancellation availability in operation snapshots

## Overview

Return a boolean alongside the current revision. Keep cancellation unavailable until the service handles it.

## Motivation

The first-party reader requires both fields. An absent flag hides an otherwise readable operation.
Permission to read the status cannot establish permission to cancel it.

## Changes in Detail

Derive `cancellable` when rendering the authorized snapshot. Check permission for the complete response.
Never persist this caller-facing hint in the operation or include it on replay pages.

## Testing Plan

Reject injected availability on write. Deny the whole snapshot if the flag is restricted.
Read a recorded transition through the current client and check recovery at the original cursor.
Run focused tests, Polylith and the full test plan.

## Deployment Plan

Only the opt-in service changes. Keep requests to cancel disabled until cancellation serializes with
dispatch and completion and checks current control and the operation revision. Rolling back hides
operation details from readers that require the flag. No data migration is necessary.

## Related Issues/PRs

- [Service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Consumer](https://github.com/miniforge-ai/miniforge/pull/3469)
- [Operation replay](../../specs/normative/N5-delta-sandbox.md#operation-replay)

## Checklist

- [x] Preserve the cursor, position and revision.
- [x] Keep the change in the service and leave the portal unchanged.
