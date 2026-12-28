<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Confirm the first shared-kernel acquisition

## Overview

Add an API surface class 1 controller read for the first active
shared-kernel lease. It returns the lease and any recorded workload UID.

## Motivation

A local controller can lose its reply after the provider accepts a request.
Repeating acquisition could create another generation. Kubernetes reserves
the placement tag for dedicated workers with a separate network policy.

## Changes in Detail

Match the acting tenant and principal, the protected grant ID, the exact
request and its recorded digest. Exclude tagged requests and namespace keys.
Require generation one on the entry and lease. Check the active lease,
including provider identity and grant status. Confirm the complete
row and revision before returning the result. A durable adapter must
support exact confirmation. A test memory store can reread the row. Keep the hosted placement lookup unchanged.

## Testing Plan

Reject a different actor, request, grant or generation. Revoke the grant,
replace the provider UID and release during the final read. Simulate
confirmation failure, a revision change and a changed record. Confirm a
matching lookup does not perform another acquisition.

## Deployment Plan

Use a pinned controller store and read the original grant ID and request
from authenticated admission records. Verify the recorded workload UID
against the live pod independently. Recheck authority before any use.
On a miss or rollback leave uncertain operations pending for reconciliation.
No migration, provider policy change or new wire fields are required.

## Related Issues/PRs

- [Local Sandbox service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Admission](https://github.com/miniforge-ai/miniforge/issues/3165)

## Checklist

- [x] Preserve dedicated worker checks.
- [x] Exercise stale authority and replacement cases.
