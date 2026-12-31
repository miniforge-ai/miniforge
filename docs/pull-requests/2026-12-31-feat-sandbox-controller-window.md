<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Bind withdrawal to the active lease controller

## Overview

Arm an independently authorized standalone access window against the
original file ledger and controller. The interface has API surface class 1.

## Motivation

A verified stop decision needs a working execution fence even after
access expires or the provision grant disappears. An audit failure must
never delay the stop or turn a partial result into success.

## Changes in Detail

Match the tenant, owner, environment task, lease and current grant.
Limit access to the earlier authorized window. Recheck live readiness
between two clock samples. Loss of lease authority closes access until
reconciliation. Use the pinned controller to cancel work, try the separate
preview stop and return pending audit debt. Leave removal to the
independent cleanup path.

Queue probe and cancellation receipts in memory. Keep the queue in the
supervisor even on refusal and publish outside the service lock. Remove
only the exact acknowledged head. An audit backlog closes access at the
configured threshold. It cannot prevent stop receipts from being captured.
Process loss requires reconciliation against protected bindings.

## Testing Plan

Acquire a real controller lease on the fake provider. Withhold the grant,
reach lease expiry, replace the expected ledger identity and present a
different owner or generation. Check refusal after restart and preserve
uncertainty while still attempting preview withdrawal. Block the audit
sink, fill the queue and replay an old acknowledgement.

## Deployment Plan

Require a verified prior decision and a generation-specific preview stop.
Hold the service fence for all access decisions. Trigger withdrawal on
expiry, release, revocation or loss of authority. Retain the private
report for separate audit retry. Keep access closed after restart or
rollback until the original leases and outstanding stops are reconciled.

## Related Issues/PRs

- [Admission](https://github.com/miniforge-ai/miniforge/issues/3165)
- [Standalone lifecycle](https://github.com/miniforge-ai/miniforge/issues/3167)

## Checklist

- [x] Require the original ledger and acting principal.
- [x] Retain the stop independently of workload authority.
- [x] Keep deletion and audit publication separate.
