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

- Pin tenant, caller, human and session. Match the request reference and digest to
  `[:targets :plan]`. Store project, definition and dataset IDs from this resolver
  separately. Reject client IDs. Check each descriptor, creator and permission
  before recording independent task and environment IDs.
- Allow retries with the original key, version, reference and digest. Check the
  same human's current read access on the stored project before confirming or
  exposing conflicts. Reconnecting cannot transfer the session or repeat work.
- Hide damaged, misplaced or unreadable records even after contention.
  Keep write and confirmation diagnostics private.
  Only explicit absence allows insertion. Store pin failures remain distinct.
- Checksum intents and accounts. Conditionally charge count, spend and slots
  per root, tenant and project. Cap claims at 64 including settlements.
  Release slots only on independent confirmation. Reread after conflicts.

## Testing Plan

Exercise denial, revocation, replay, restart, corruption, concurrency, lost
acknowledgments and overflow. Run focused, integration and full tests.

## Deployment Plan

Enroll dedicated service-owned file ledgers once with `store/store-identity!`.
Keep the original identity in separate trusted storage. Refuse missing or
replaced stores. Never accept pins, limits, policy or settlement evidence from
clients. Retry conflicts with identical inputs.

Use a single service process with exclusive control over the protected ledger
directory and its ancestors. Exclude external writers and administrative moves.
Create one `(java.util.concurrent.Semaphore. Integer/MAX_VALUE)` per directory.
Share it across all handles. Every call takes
`{:ledger file-store :expected saved-pin :gate semaphore}` and holds a permit
from before the generation check through completion, including failed calls.

Before maintenance or rollback, stop accepting requests and acquire all
`Integer/MAX_VALUE` permits. If interrupted or unsuccessful, leave the directory
untouched. Never return these permits. This drains active operations and blocks
old handles. Preserve ledgers. Reopen only after verifying the original pin.
This process-local gate cannot exclude a privileged external rename. Refuse
deployments that cannot guarantee exclusive ownership.

## Related Issues/PRs

- [Admission](https://github.com/miniforge-ai/miniforge/issues/3165) remains open.
- Uses [the checker](https://github.com/miniforge-ai/miniforge/pull/3426) for #3162.

## Checklist

- [x] Persist the original operation before returning its ID.
- [x] Check active reader access on retry.
- [x] Keep reservation accounting independent of grants and dispatch.
