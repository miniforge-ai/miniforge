<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Publish pending controller receipts

## Overview

Add a private publisher to the standalone lease window. Each call
confirms at most one controller receipt. The interface has API surface
class 1. No client or wire contract changes.

## Motivation

Access checks and withdrawal share a bounded publication queue. In a
local Orders trial the original lease reached its limit of 512 during
a clone reset. Its access window closed as designed. Waiting until
teardown to publish every receipt made this failure avoidable.

## Changes in Detail

A separate consumer reads the oldest receipt. It checks the original
tenant, principal, task, run, environment UID and generation. It signs
the receipt with the pinned store identity, tenant key and revision.
The publisher inserts the first record or verifies an exact prior
record after a lost reply. Only durable confirmation allows removal.
A concurrent append can leave the same head pending for another try.

## Testing Plan

Run the admission window, containment and cleanup tests. Exercise a
two-entry queue with the controller and a fake provider. Refuse a
replaced ledger, wrong owner, stale generation and changed record.
Lose the write confirmation, change signing custody, interrupt
publication and append another receipt during confirmation. Confirm
cancellation and check that the pending queue drains in order.

## Deployment Plan

Keep one private queue per principal and lease. Schedule a single
consumer outside the service fence with a dedicated protected ledger,
its original identity and signing custody. Treat pending as a reason
to retry with backoff. Never block withdrawal on an audit write.
Continue until the producer stops and the queue drains. A process
restart still requires independent reconciliation of access and
withdrawal. For rollback stop new access, withdraw existing leases,
drain outstanding receipts and preserve the signed records.

## Related Issues/PRs

- [Standalone lifecycle](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Controller window](https://github.com/miniforge-ai/miniforge/pull/3781)

## Checklist

- [x] Keep the access limit unchanged.
- [x] Confirm the exact record before acknowledgement.
- [x] Preserve the separate withdrawal and cleanup decisions.
