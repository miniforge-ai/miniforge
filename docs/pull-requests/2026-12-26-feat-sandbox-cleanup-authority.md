<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Require independent authority and inventory for cleanup

## Overview

A trusted controller can reconcile the original resource after the workload grant has expired.

## Motivation

Withdrawal alone cannot authorize deletion. Even an acknowledged delete cannot establish complete removal.

## Changes in Detail

- Require a verified cleanup decision covering the original owner, installation, operation, environment and lease.
- Check the pinned controller, inspect both access paths and record the exact intent before calling release.
- Recheck the deadline after recording. Confirm removal only from a fresh observation of absence.
  An already absent target needs no further release. Keep unknown outcomes outstanding.

## Testing Plan

Substitute a different owner, generation, decision and installation. Lose audit storage or the provider reply.
Check that a stale observation cannot confirm absence and retry after removal does not delete again.
Run focused tests, Polylith and the full test plan.

## Deployment Plan

Keep disabled until the service can verify the decision and supply the original owner's established context,
a pinned controller and time source for that installation. Serialize cleanup with authority changes,
reactivation and dispatch. Keep the namespace reserved until independent inventory covers all resources.

The observer echoes the target and fresh challenge with a unique observation UUID. Report withdrawn only
when execution and preview have stopped for the exact UID and generation. Report absent only after a complete
independent check. All other responses leave cleanup unknown. The recorder returns the unchanged intent
only after durable publication. Record the result separately before reporting success. On rollback preserve
the protected ledger, pending intents, debt and inventory for reconciliation.

## Related Issues/PRs

- [Authority](https://github.com/miniforge-ai/miniforge/issues/3165)
- [Standalone service](https://github.com/miniforge-ai/miniforge/issues/3167)

## Checklist

- [x] Keep cleanup separate from workload grants and outage containment.
- [x] Leave provider qualification and service activation open.
