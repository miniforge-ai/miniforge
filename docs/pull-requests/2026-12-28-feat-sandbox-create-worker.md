<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Acquire a lease for one admitted create

## Overview

Connect the local operation journal to standalone provision and the
file-backed environment controller. Keep the worker in the opt-in service.

## Motivation

A lost response can leave an active lease. A second allocation could
spend the same approval twice. Recovery must identify the first allocation
without restoring authority to a caller who has lost access.

## Changes in Detail

The API surface class 1 worker resolves the original scope from the admission.
Keep the original admission time even if the journal first becomes available
later. Record the decision and provisioning transition before dispatch.
Recheck current authority under the service lock at handoff. Keep the
original identifier mapping while the issuer confirms the stored intent
and current permissions. This allows dispatch with one store permit.

A separate adapter binds the target and acting principal to a pinned lease
store and the confirmed provision grant. Use the shared-kernel request
without a hosted placement label or namespace key. Reopen the store to
confirm the first generation against the original effect, grant and
request. A changed revision invalidates a pending confirmation.
Release operation ownership before taking the service lock to publish the
result. Leave uncertain outcomes open for reconciliation.

## Testing Plan

Exercise stopped operations, policy changes, session replacement and expiry.
Delay the initial journal write and compare the event with the original
request time. Simulate lost journal acknowledgments and a lost provider reply. Replace
the lease store during handoff. Check recovery after reopening the original
store, with no second launch.

## Deployment Plan

Supply the same lock used by the service, current authorization and a
trusted plan resolver. Protect the grant and lease directories. Reconcile
unknown results before retrying. The worker stops at acquisition.
Only separate verification can establish readiness. Stop dispatch and
retain pending operations and leases for recovery on rollback.

## Related Issues/PRs

- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Admission](https://github.com/miniforge-ai/miniforge/pull/3563)
- [Lease confirmation](https://github.com/miniforge-ai/miniforge/pull/3616)
- [Recovery](https://github.com/miniforge-ai/miniforge/pull/3571)
- [Acquisition journal](https://github.com/miniforge-ai/miniforge/pull/3572)

## Checklist

- [x] Keep handoff under the service lock.
- [x] Check the controller with private file stores and a test provider.
