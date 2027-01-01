<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Recover signed Orders observations

## Overview

Keep the first independent result of a claimed reset or clone in the
protected action ledger. These helpers have API surface class 1.

## Motivation

A worker can stop between observing a result and recording its final
journal event. A replacement must recover the same evidence without
repeating a reset or creating a second clone.

## Changes in Detail

The worker checks the claimed action and confirms the observation
under the service lock. Its signature binds the action, result, tenant,
revision and original identities of both stores. A retry can confirm
only the same record. Readers check the signature, durable contents,
current actor and access before returning the observation. The journal
and disclosure checks still apply to a receipt.

## Testing Plan

Exercise a real file ledger with both actions. Reopen the observer,
resume journal completion and read the receipt through local status.
Check that a changed result, rejected signature, lost lock, different
journal or withdrawn permission leaves the result unavailable.

## Deployment Plan

Keep the original stores and signing keys. Run one worker under the
service lock. Supply an independent verifier and confirm the exact
evidence and current access to both objects on writes and reads.
If the worker stops before it saves a result, reconcile the original
attempt independently. Never infer permission to retry an effect.
For rollback, pause settlement and keep the signed records intact.

## Related Issues/PRs

- [Standalone lifecycle](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Result disclosure](https://github.com/miniforge-ai/miniforge/pull/3808)

## Checklist

- [x] Keep verification separate from publication.
- [x] Confirm the original signed entry on retry.
- [x] Preserve existing client and wire formats.
