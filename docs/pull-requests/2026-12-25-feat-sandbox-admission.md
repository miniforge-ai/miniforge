<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox): Record standalone creates and account for sibling reservations

## Overview

Record standalone human create intents and one level of child reservations.

## Motivation

Retries must preserve the operation ID and the remaining parent budget across restarts.

## Changes in Detail

- Bind the authenticated tenant, caller, principal and original session to a pinned
  plan and resolved targets. On first use, supply the trusted resolver's plan
  reference, digest, project, definition and dataset IDs in `[:targets :plan]`.
  Match the request reference and digest and check each object against its descriptor.
  Store the three IDs separately from the original request. Reject client-supplied IDs.
  Verify authoritative creators, creation rights and
  operation visibility before inserting independent task and environment IDs.
- Require the same human and fresh read rights before confirming a retry or
  exposing conflicts. The original key, version, reference and digest suffice for
  a retry. Check read access against the stored project without resolution. A new login
  cannot change the session or repeat the effect.
- Use conditional writes for spend, count and concurrency. Bind each claim to
  its root, tenant and project. Limit each root to 64 claims including settlements.
  Release only slots after independent confirmation. Reread after a conflict.
- Checksum the immutable intent and each account including all charges and
  settlements. A damaged operation cannot establish read authority. Return the
  same refusal as an invisible operation. Never grant capacity from a damaged account.

## Testing Plan

Exercise denial, revocation, replay, restart, corruption, concurrency, lost
acknowledgments and overflow. Run focused, integration and full tests.

## Deployment Plan

Enroll dedicated service-owned file ledgers once with `store/store-identity!`.
Keep the original identity in separate trusted storage. Pass
`{:ledger file-store :expected saved-pin}` on every call. Refuse missing or
replaced stores. Never accept pins, limits, policy or settlement evidence from
clients. Disable callers and preserve ledgers on rollback.

## Related Issues/PRs

- [Admission](https://github.com/miniforge-ai/miniforge/issues/3165) remains open.
- Uses [the checker](https://github.com/miniforge-ai/miniforge/pull/3426) for #3162.

## Checklist

- [x] Persist the original operation before returning its ID.
- [x] Check active reader access on retry.
- [x] Keep reservation accounting independent of grants and dispatch.
