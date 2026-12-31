<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Retry withdrawal audit without repeating the stop

## Overview

Retain a private report of a standalone withdrawal and track its audit
acknowledgment across restart. The additions have API surface class 1.

## Motivation

An audit outage cannot delay a preauthorized stop. A lost reply also cannot
justify repeating the workload action, inventing a success or deleting a
resource. Keep observed containment separate from the audit result.

## Changes in Detail

Use a stable tenant, operation and event address for each report. Sign the
store identity, revision, binding, trigger, original time and both
attempted stop outcomes. Confirm
the exact row under the pinned store identity before retrying publication.

The audit writer must authorize the append, deduplicate the event and
confirm the entire report after durable publication. Only then replace the
pending row with a signed acknowledgment. Keep the original report intact.
No provider or preview control is supplied to the retry.

## Testing Plan

Exercise both stop paths and a lost acknowledgment. Reopen the ledger and
inspect the two identical audit submissions. Refuse changed scope, altered
content, stale revisions, a different signing key and a replaced store.
Copy both pending and acknowledged rows into a second pinned ledger with
the same signing key. Require refusal before publication or acknowledgment.
Check interruption and fatal failures.

## Deployment Plan

Before activation arrange independent stop authority and retain the
binding. Close access first. Under a single service fence, use a private
file ledger with a protected identity and signing custody. Retain stable
addresses with the protected operation. Do not expose raw records.

Pending reports need audit retry. An unknown result needs reconciliation.
If storage fails, reconcile every potentially live binding before restoring
access. A recorded audit leaves the original outcome unchanged. On rollback
keep the fences closed and preserve records and keys through retention.

## Related Issues/PRs

- [Authority](https://github.com/miniforge-ai/miniforge/issues/3165)
- [Service](https://github.com/miniforge-ai/miniforge/issues/3167)

## Checklist

- [x] Keep audit retry separate from withdrawal and cleanup.
- [x] Reject conflicting reports at the same address.
