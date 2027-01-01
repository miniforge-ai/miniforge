<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Drain a registered local service

## Overview

Add a private control for one local listener. The host can stop
admission, wait for workers and check whether the installation can
change hands. API surface class 1. No new wire or operator commands.

## Motivation

The listener can remove its Unix socket while a worker is still
waiting on the provider. Treating that shutdown as permission to
upgrade could orphan an acquisition or lose a pending receipt.

## Changes in Detail

The host starts one listener after explicit enrollment. The registration
lock serializes readiness, worker admission and the drain request.
Each synchronous worker runs outside the lock and holds a reservation
until it returns or throws. Drain closes new admission permanently.

After listener shutdown and the last reservation, the host must provide
a fresh independent inventory. Require the original registration,
zero workers, leases and pending operations, confirmed reconciliation
and durable state. A failed check can be retried. Each call reads again.

## Testing Plan

Use a protected installation and real local socket. Check denied startup,
a drain during readiness, duplicate startup, a worker exception and
shutdown with work in flight. Refuse even a clear inventory until the
worker returns. Check late pending work, changed registration, missing
fields, interruption, fatal errors and restart with the original session.

## Deployment Plan

Use one controller per reserved installation. Run the listener and each
synchronous worker outside the lock. Keep normal worker authorization.
Keep withdrawal, reconciliation and receipt publication available while
draining. Include all outstanding effects and receipts in the inventory.
Hold the registration lock from the final check through handoff. If any
observation is unavailable, defer replacement. Recover interrupted
shutdown independently. For rollback, use the same drain procedure and
retain the signing keys, ledger and installation. This change provides
no automatic installer, deletion or provider qualification.

## Related Issues/PRs

- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Upgrade and rollback](https://github.com/miniforge-ai/miniforge/issues/3170)

## Checklist

- [x] Keep enrollment separate from startup.
- [x] Verify listener and worker shutdown independently.
- [x] Retain durable data across service replacement.
