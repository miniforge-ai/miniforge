<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-runner): reconcile cancellation of a fenced successor

## Overview

Permit the cancellation adapter to stop the current successor worker through an
acknowledged chain fence while retaining the original service attempt in its
control proof.

## Motivation

The service's root attempt remains unchanged during checkpoint continuation.
Its cancellation receipt must bind the exact successor worker, lease and
placement without advancing the service attempt.

## Changes in detail

- Add opt-in successor fencing to the cancellation callbacks. Current authority
  must supply the exact root attachment; the adapter acknowledges the current
  leaf fence itself, then uses the existing lease stop and cleanup.
- Retain the acknowledged stop marker with the exact target. Recover a missing
  target receipt from confirmed chain evidence and verified settlement.
- Enable successor fencing explicitly through the existing hosted service attachment
  options, while retaining the exact root job revision and policy checks.

## Testing plan

Synthetic durable tests stop worker attempt 2 and prove service attempt 1.
They refuse an unfenced or substituted root, withdraw the attached credential,
verify deletion, and replay a receipt without a second native stop. A separate
case loses the entire target publication after the chain fence and recovers
the admitted successor cleanup and verified receipt through the read callback.
A failed, settled leaf can fence continuation without another native stop.
The composed job-service test queues and reconciles cancellation of a real
durable successor attachment, including credential withdrawal and the applied
and verified control states. A terminal failed successor without admission
refuses its queued cancellation and preserves the failed job outcome. A lost lease write
remains unresolved after independently verified deletion and terminal settlement; the reader
then confirms non-dispatch without implying the lease write was recovered. Focused component tests passed 22 tests /
280 assertions, and project integration passed 6 tests / 127 assertions. The HTTP recovery
cursor regression retained from the attachment stack passed ten consecutive runs (1 test / 7 assertions each).

## Deployment plan

Only opt in with `:successor-fencing? true` when the current placement callback
reconfirms the root service job, policy and scope inside the deployment fence.
The callback supplies the exact root attachment, including a settled root while
the service attempt is running. Pass the option to the hosted cancellation
attachment before enabling checkpoint continuation.

## Related issues and PRs

- Refs #2515.
- Depends on merged #3123, #3124, #3126, #3127 and #3130.
- Base: main; attachment #3124 merged as bbc79c8bc.
- Live native/EKS, pre-attachment acquisition, provider wait availability and broader resource qualification remain open.

## Checklist

- [x] Focused synthetic tests pass.
- [x] Adversarial and rules reviews complete.
- [x] Normal pre-commit checks pass.
