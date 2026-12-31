<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Admit local reset and clone requests

## Overview

Use the authenticated client to request a reset or a clone and to page
through the permitted activity of one environment. The client uses
API surface class 2. The service helpers use class 1.

## Motivation

The operator may lose a reply before learning the operation UUID.
An authorized retry must find the original operation even if the
environment has changed. Each read needs a new access decision.

## Changes in Detail

Advertise installed actions only. Copy and validate the bounded request
before negotiation. Bind admission to the enrolled session, target,
selected environment, lease and current policy. Reject ambiguous rows.
Check that the authority lock survives each callback. Resolve operation
reads through the action journal when the create store reports no match.

## Testing Plan

Lose the reply and retry after the source revision changes. Verify
separate reset and clone operation IDs. Check source and target fields,
page an empty timeline and retry with a stale cursor. Withdraw visibility
and confirm that retries, status and events no longer reveal the action.

## Deployment Plan

Enable the routes only with a pinned store, separate approval and live
read checks under the service lock. Keep the worker separate. Admission
alone cannot start a provider action. To roll back, remove the routes
and preserve pending requests and the operation journal for recovery.

## Related Issues/PRs

- [Sandbox delivery](https://github.com/miniforge-ai/miniforge/issues/3162)
- [Local lifecycle](https://github.com/miniforge-ai/miniforge/issues/3167)

## Checklist

- [x] Preserve the original operation after a lost reply.
- [x] Recheck current authorization before replay.
