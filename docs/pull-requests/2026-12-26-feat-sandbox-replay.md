<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Retain and replay operation observations

## Overview

Record an operation snapshot and its observation in one signed ledger entry.
Replay a complete authorized page of up to 100 events from a verified position.
This is internal to the opt-in Sandbox lifecycle component.

## Motivation

A create can fail before allocation. A client that loses its reply must be
able to recover the operation without an environment ID. A stale cursor must
never expose another operation or let the reader skip a gap.

## Changes in Detail

- Bind cursors to the tenant, operation, event version, caller, principal and
  current authorization digest. Rebuild that context from trusted service data.
- Compare the entire prior ledger row before replacement. Confirm recovered
  reads and unchanged retries. Bind the signature to the store revision.
- Advance the operation revision on a changed projection and the position on
  every new event. Preserve the clone source and allocated target through
  expiry. A repeated event UUID must match the digest of the whole original
  observation, including the producer.
- Keep observations through the first anniversary of recording in UTC.
  Remove only an eligible prefix after terminal state, reconciliation and
  holds have all been checked. Keep event digests and the high watermark.

## Testing Plan

Exercise lost replies, refused writes, mismatched confirmations, changed
targets, incompatible cursors, partial authorization and expiry across a
reopen. Test the last expired position, its predecessor, an empty page and a
concurrent append. Run the opt-in checks, Polylith, lint and full test plan.

## Deployment Plan

Keep this local format in a private, generation-pinned file ledger with
exclusive service ownership and dedicated key custody. Retain the key across
restarts. The signature alone cannot detect restoring an older store.
Require an authorization read boundary through delivery. The service owns
transition checks, resource bindings, lease fencing, recording time and
capacity limits. On an uncertain write, stop dispatch, reopen and reconcile.
No live store, client or HTTP route is enabled here. Roll back by disabling
the integration and retaining the ledger and key for recovery.

## Related Issues/PRs

- [Lifecycle service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Independent Sandbox](https://github.com/miniforge-ai/miniforge/issues/3162)
- [Observation contract](../../specs/normative/N3-delta-sandbox.md)
- [Operation replay](../../specs/normative/N5-delta-sandbox.md#operation-replay)

## Checklist

- [x] Keep workflow events and default products unchanged.
- [x] Withhold a restricted page and its cursor in full.
- [x] Leave transport, service wiring and live qualification to subsequent work.
