<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Bind a child execution to an existing reservation

## Overview

API surface class 1 extends the opt-in standalone accounting interface.
A human can lend a single level of bounded execution to an agent session.
The service supplies verified records for both sides of the relationship.

## Motivation

A retried command can outlive its parent authorization. Reusing the
reservation writer at dispatch could charge a new operation during a
check or mistake a settled claim for an active one.

## Changes in Detail

- Compare the authenticated owner and recipient with both current
  holders. Require distinct principal and session IDs, explicit depth,
  matching scope and one child task and attempt.
- Derive the pool and claim for the existing reservation ledger. Bind the
  request and both decisions in the claim fingerprint. The child spends
  one count and one slot with an explicit ceiling in microdollars.
- Confirm the exact unsettled claim on the pinned store and check the
  validity window again after confirmation. Missing, revoked, modified,
  unconfirmed or settled inputs cannot prove a live reservation.

## Testing Plan

Test role, session, lease and attempt changes, expiry during storage
confirmation, missing and replaced stores, revocation after queuing,
settlement and restart. Rerun sibling accounting and controller tests.

## Deployment Plan

Keep delegated dispatch disabled until integrated with current authority
and provider fencing. Never accept these records or decisions from clients.
The issuer must authenticate the immutable root and child, validate their
current status, and keep one unique ID per grant. Use SHA-256 over the
canonical full lease binding, effective policy and exact typed request
respectively for the three protected digests. Include the plan, operation
revision and idempotency key in the request binding.

Use the [original ledger ownership rules](2026-12-25-feat-sandbox-admission.md#deployment-plan).
Reserve before queuing. Hold the same authority and settlement fence from
the fresh checks through conditional dispatch. Require live relationships,
policy, lease, remaining spend enforcement and single dispatch ownership.
Keep the allocation for independent settlement even after revocation.
On rollback stop new work, drain and preserve the ledger. No migration.

## Related Issues/PRs

- [Standalone authority](https://github.com/miniforge-ai/miniforge/issues/3165)
- [Reservation accounting](https://github.com/miniforge-ai/miniforge/pull/3450)
- [N16 delegation](../../specs/normative/N16-sandbox.md#22-decision-and-delegation)

## Checklist

- [x] Preserve direct admission and refuse delegated provision.
- [x] Keep subdelegation off.
- [x] Check without creating or releasing a claim.
