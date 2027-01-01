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
Pass the admitted expiry and original pod UID through channel setup.
Release input only on the confirmed connection. Require a clear
cancellation register before authorization, delivery and verification.

Retain the first seed attempt. Reconcile through an independent
application challenge. Recheck access after the reply. Confirm the
authorized operation snapshot before each verification step.
Record the evidence reference once. Require the same protected
observation and current inventory before publishing readiness.

## Testing Plan

Withdraw permission during acquisition lookup. Require the same live
authorization after the workload check before using its result.

Lose a seed response, release the lock during placement lookup and
revoke the grant before the next read. Change the session, workload,
plan, lease generation, timeout, credential pin and installation store.
Recover after losing an evidence acknowledgment. Reject mismatched
snapshots, switched verification stores, changed evidence and permission
withdrawal. Check for a single seed and a single ready transition.
Assert both requests fit the bounded input frame and carry the
original UID and deadline. Refuse ordinary execution. Record stops
before, during and after authorization and withhold the register.

## Deployment Plan

Use the protected service lock and pinned stores. Require independent
inventory and authority checks and a trusted operation snapshot reader.
Initialize the cancellation register before service startup. Enable
only providers with the bounded private input protocol. Reconcile
late work separately after a stop. Keep access closed on uncertainty. A past ready transition grants
no current access. To roll back, stop delivery and verification.
Retain the credentials, attempt records, evidence and journals for
reconciliation and independent cleanup.

## Related Issues/PRs

- [Bounded workload input](https://github.com/miniforge-ai/miniforge/pull/3795)
- [Cancellation register](https://github.com/miniforge-ai/miniforge/pull/3794)
- [Local data](https://github.com/miniforge-ai/miniforge/issues/3166)
- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Lease controller](https://github.com/miniforge-ai/miniforge/pull/3777)

## Checklist

- [x] Keep the seed separate from the application challenge.
- [x] Confirm permission and the original workload on each call.
- [x] Require the original evidence on replay.
