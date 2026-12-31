<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Observe an original allocation after withdrawal

## Overview

Add a read-only controller query for trusted recovery of an untagged
shared-kernel allocation. The existing live lease query is unchanged.

## Motivation

After a lost reply the journal can lack a receipt for a completed
allocation. Withdrawal and readiness loss must leave it possible to
identify that resource for reconciliation without permitting use.

## Changes in Detail

Supply the original acting principal, grant ID and request from protected
records. Confirm tenant, principal, request digest and stored request,
the derived namespace and the exact generation one lease. Independently
compare the provider UID and generation, then confirm the same ledger
row and revision. The response includes the creation workload UID when
recorded. A workload still requires its own identity check.

## Testing Plan

Revoke the grant, remove readiness, substitute the caller, grant and
request, change the observed UID or generation, and replace the ledger
record during confirmation. Exercise the live query alongside recovery.
Check the provider and ledger for unintended writes.

## Deployment Plan

Only call from a trusted worker with a pinned lease store and provider.
Use the result as allocation evidence only. Verify current authority,
workload identity and readiness separately before use. On rollback
disable the new reader and retain unresolved operations for reconciliation.
There is no migration or wire change.

## Related Issues/PRs

- [Independent service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Recovery](https://github.com/miniforge-ai/miniforge/pull/3571)
- [Create handoff](https://github.com/miniforge-ai/miniforge/pull/3750)
