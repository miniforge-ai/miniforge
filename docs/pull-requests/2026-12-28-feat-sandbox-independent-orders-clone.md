<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Seed an independent clone from the orders baseline

## Overview

The API surface class 1 orders clone uses the source's approved recipe.
The destination needs its own lease, storage, credential and reference ledger.

## Motivation

A payment changes the running application. The same approved recipe should
still create the original unpaid order in an independent environment.

## Changes in Detail

Confirm the original seed and current source revision. Require current
source read and destination create authority. Refuse a shared provider
identity, storage allocation, credential digest or reference store.

Write the origin and both ledger pins in a fresh destination ledger. Use
the same conditional delivery and independent application read as create.
A lost response requires observation of that exact clone.

## Testing Plan

Pay the source order and drop the clone reply. Verify the untouched
baseline in the destination. Try replacing either store, revoking access
during a read and recovering a destination that already contained data.

## Deployment Plan

The controller first authorizes both objects, allocates a new destination
and measures both resources. Protect the ledgers and supply authenticated
observations. Hold both fences and enforce the lease deadlines. The clone
grants no preview or execution permission. On uncertainty keep access
closed. On rollback preserve both ledgers for reconciliation.

## Related Issues/PRs

- [Data and plans](https://github.com/miniforge-ai/miniforge/issues/3166)
- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)

## Checklist

- [x] Derive rows from the pinned recipe.
- [x] Verify source and destination identities during recovery.
