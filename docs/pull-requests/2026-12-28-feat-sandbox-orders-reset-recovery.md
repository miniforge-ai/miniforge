<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Recover an orders reset without repeating it

## Overview

Add an API surface class 1 reset operation to the opt-in orders component.
The controller holds the service fence and owns access decisions.

## Motivation

The application can commit a reset and lose its reply. A second submission
could repeat a destructive action. Moving the reference forward too soon
could make an incomplete reset look ready.

## Changes in Detail

Require confirmation, the expected revision and the approved plan. Check
the original seed against the tenant, environment, run, target, generation
and provider identity. Reserve the operation and revision before handoff.
A partial reservation cannot authorize submission or recovery.

Keep the reference unchanged on submission. To recover, authorize both
reset and read. Check a new challenge, scope, next revision and joined
orders on the original lease. Replace the expected reference conditionally.
If already published, verify it again without a write.

## Testing Plan

Drop a reply after payment and reset. Deny a second submission. Change
the lease, claim, plan and authority. Race another writer against the
read and require a new observation. Check wrapped interrupts and errors.

## Deployment Plan

Before calling, revoke stale access, quiesce writers and revalidate the
lease. The controller must protect the ledger, keep the fence through
reconciliation and enforce the deadline and permissions on every call.
A submission receipt grants no access. Withhold access on uncertainty.
If the application never advanced, retain the claim for investigation.
On rollback stop new submissions and preserve pending claims.

## Related Issues/PRs

- [Orders data](https://github.com/miniforge-ai/miniforge/issues/3166)
- [Standalone service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Seed delivery](https://github.com/miniforge-ai/miniforge/pull/3580)

## Checklist

- [x] Bind one confirmed request to the original lease.
- [x] Require a fresh application observation before publishing data.
