<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Recover an acquisition after a controller restart

## Overview

Confirm the outcome of a standalone acquisition using the protected tenant, operation and provider target.

## Motivation

After losing the provider reply the controller can also lose its in-memory grant reference.
Recovery still needs to identify the original effect after grant revocation or session loss.

## Changes in Detail

The API surface class 1 recovery call holds operation ownership during reconciliation.
It checks the pinned grant reference, original proposal and signed decision before probing the provider.
It shares the existing settlement checks and exact lease matching with the prepared caller.
The controller receives the operation ID and a failure or confirmed acquisition.
Only a confirmed acquisition carries the observation. Silence remains unresolved.

## Testing Plan

Reopen the file ledger after losing a reply, revoke the grant and check independent
reconciliation. Exercise wrong targets, missing confirmations, prepared but unsubmitted work,
definite failure and recorded success. Verify one launch. Run focused tests, Polylith and the stable suite.

## Deployment Plan

Allow only the trusted recovery worker to use the protected ledger and read-only observer.
Keep receipts private. Recheck live authority and lease generation before further use.
Preserve unsettled effects and their original stores across rollback. Never relaunch on uncertainty.

## Related Issues/PRs

- [Standalone authority](https://github.com/miniforge-ai/miniforge/issues/3165)
- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Provision issuer](https://github.com/miniforge-ai/miniforge/pull/3487)

## Checklist

- [x] Keep reconciliation independent of caller access.
- [x] Preserve operation ownership and evidence checks.
