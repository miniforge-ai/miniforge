<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Confirm an approved orders placement

## Overview

Keep one signed dispatch decision per local orders operation. Recheck
the current admission and authorization on every read.

## Motivation

A worker recovering from a lost response needs to know which target,
policy and deadline the service approved. Reopening a store must never
restart the lifetime or turn read access into launch authority.

## Changes in Detail

Read the service timestamp and original placement identifiers from
the pinned admission store. Require explicit approval for the exact
placement under the service lock. Sign the decision with both store
identities, actor scope and operation key. Store only the signature.
Confirm it against current inputs and recheck authority before returning.

## Testing Plan

Reopen a delayed admission. Try a different target, longer lifetime,
other session, revoked role, copied signature and replaced ledger.
Withdraw approval during confirmation. Verify the original row survives.

## Deployment Plan

Supply protected signing custody and a private file ledger. Retain
the original policy inputs, absolute expiry and admitted request.
Verify current session, budget, target and stop state under the same
lock as the worker. Use recording mode only for initial approval.
Reconcile in read mode. Refuse missing records during recovery.
Keep the provider preflight and grant checks in place. To roll back,
stop approving new placements and preserve records for reconciliation.

## Related Issues/PRs

- [Standalone authority](https://github.com/miniforge-ai/miniforge/issues/3165)
- [Sandbox service](https://github.com/miniforge-ai/miniforge/issues/3167)

## Checklist

- [x] Confirm original admission and policy.
- [x] Reject expired and substituted decisions.
- [x] Keep launch authority separate.
