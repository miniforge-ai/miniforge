<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox): Record standalone creates and account for sibling reservations

## Overview

Persist one immutable human create intent and account for reservations under
one trusted parent in the opt-in Sandbox component. These are inputs to later
admission checks. Neither entry point issues a grant or dispatches work.

## Motivation

A lost response must not allocate another operation. Siblings and retries must
not spend the same capacity twice, even after the service restarts.

## Changes in Detail

- Bind the create to the trusted tenant, caller and principal, the original session,
  the pinned plan and the resolved project, definition and dataset. Persist task and
  environment UUIDs under a standalone domain. No workflow identity is synthesized.
- Use a conditional ledger insert. Require creation rights and operation visibility
  on first write. On retry, check the same human and current read rights before
  exposing an operation reference or intent conflict. A fresh login cannot change
  the original session or initiate another effect through replay.
  A missing key and an unreadable operation return the same refusal to a revoked caller.
  Check read permission before attempting confirmation. On first use the service
  supplies authoritative target descriptors with creators. Compare tenant, kind,
  project and object ID to the queued intent before applying creator-only grants.
- Account for a single level of child claims under an immutable parent budget.
  Conditional writes protect spend, concurrency and counts. A losing writer must
  reread before retrying. Release only slots after independent confirmation.
  Bind each allocation to its root, tenant and project. Retain at most 64 claims
  per root to bound the local snapshot, even if the configured count is higher.
  Never reuse a settled claim for new work.

## Testing Plan

Exercise denial, revocation, new logins, changed requests, store restart,
lost acknowledgments, concurrent writers, damaged accounts and overflow. Run
the opt-in and ledger integration checks, Polylith checks and full tests.

## Deployment Plan

Use dedicated service-owned file ledgers. At initial enrollment only, call
`store/store-identity!` with creation enabled and keep the returned identity
separately in trusted storage. Supply `{:ledger file-store :expected saved-pin}`
on every call. Refuse missing or replaced generations on recovery. Never take a
pin from a client. Checksum the complete queued record for accidental corruption
in addition to comparing the request digest. Require exact row confirmation
on replay, including after an insert conflict. The service must supply
verified context, plan inputs, parent limits and settlement evidence. Never accept
these from a client. Keep provisioning disabled pending trusted grant issuance,
current authority checks, provider fencing and reconciliation. Preserve ledgers
on rollback and disable callers before reverting the component.

## Related Issues/PRs

- [Admission](https://github.com/miniforge-ai/miniforge/issues/3165) remains open.
- [Checker](https://github.com/miniforge-ai/miniforge/pull/3426)
- [Sandbox](https://github.com/miniforge-ai/miniforge/issues/3162)

## Checklist

- [x] Persist the original operation before returning its ID.
- [x] Check active reader access on retry.
- [x] Keep reservation accounting independent of grants and dispatch.
