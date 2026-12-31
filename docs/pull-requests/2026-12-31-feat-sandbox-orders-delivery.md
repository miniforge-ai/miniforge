<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Deliver the pinned orders baseline and confirm the application read

## Overview

Deliver the synthetic baseline to the original local orders workload.
Check the result independently before completing verification.
These service adapters have API surface class 1.

## Motivation

An application can commit the seed before the worker loses the reply.
A later verification can also lose its response after recording evidence.
Recovery needs the original operation and its observed result.

## Changes in Detail

Require the service lock, current authorization, the confirmed grant
and lease, the observed workload UID and time for the request.
Use the installed credential only for its original allocation.
Give the application adapter a single call on the owning thread.

Retain the first seed attempt. Reconcile through an independent
application challenge. Recheck access after the reply. Confirm the
authorized operation snapshot before each verification step.
Record the evidence reference once. Require the same protected
observation and current inventory before publishing readiness.

## Testing Plan

Lose a seed response, release the lock during placement lookup and
revoke the grant before the next read. Change the session, workload,
plan, lease generation, timeout, credential pin and installation store.
Recover after losing an evidence acknowledgment. Reject mismatched
snapshots, switched verification stores, changed evidence and permission
withdrawal. Check for a single seed and a single ready transition.

## Deployment Plan

Use the protected service lock and pinned stores. Require independent
inventory and authority checks and a trusted operation snapshot reader.
Keep access closed on uncertainty. A past ready transition grants
no current access. To roll back, stop delivery and verification.
Retain the credentials, attempt records, evidence and journals for
reconciliation and independent cleanup.

## Related Issues/PRs

- [Local data](https://github.com/miniforge-ai/miniforge/issues/3166)
- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Lease controller](https://github.com/miniforge-ai/miniforge/pull/3777)

## Checklist

- [x] Keep the seed separate from the application challenge.
- [x] Confirm permission and the original workload on each call.
- [x] Require the original evidence on replay.
