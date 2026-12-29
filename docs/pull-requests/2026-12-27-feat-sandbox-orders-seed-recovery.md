<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Recover a lost orders seed response

## Overview

Record one seed claim before submitting the approved baseline.
After a lost response, use a fresh authenticated read to confirm the result.

## Motivation

The application can commit even when the caller sees no response.
Retrying a write after restart risks changing a different environment.

## Changes in Detail

The API surface class 1 interface separates delivery from reconciliation.
The service holds the authority fence. It supplies the confirmed operation,
actor, session, plan, target, attempt, provider correlation and original lease.
Each environment gets a private durable ledger with a pinned identity.

A conditional write records the first claim. The driver can run only after
the service confirms this claim and the matching baseline. Reconciliation
requires the original ticket, a fresh challenge and the current revision.
The callbacks must enforce authorization and the deadline at handoff.

## Testing Plan

Drop the application reply and reopen the ledger. Check the submission count
and verify the independent join. Change the ticket, store, authority and
reference data. Change the cluster and namespace identifiers separately.
Test interrupted calls and wrapped failures.

## Deployment Plan

Use only with the trusted local orders driver. Hold access closed during
uncertainty. A crash before submission can leave an unused claim. Keep that
claim, withhold readiness and reconcile or clean up under separate authority.
Never remove a claim to retry a write.

## Related Issues/PRs

- [Data](https://github.com/miniforge-ai/miniforge/issues/3166)
- [Service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Application](https://github.com/miniforge-ai/miniforge/pull/3574)

## Checklist

- [x] Keep credentials outside the ticket.
- [x] Check the original generation before and after submission.
