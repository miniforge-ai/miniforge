<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-service): attach supervised hosted cancellation

## Overview

A trusted hosted deployment can attach the durable cancellation adapter to the job service's
existing provider-control and recovery ports. The deployment uses the exact supervised run/attempt
index instead of scanning placements.

## Motivation

The queued control can outlive its initial authorization or target lookup. The dispatch must
reconfirm its current stored intent, revision, policy and scope inside the deployment write fence.

## Changes in detail

- Recheck the queued intent, owner scope, current attempt and policy before dispatch to the attached lease.
- Refuse absent, unresolved or differently scoped placements without blocking unrelated recovery candidates.
- Fence provider-proof reads that may complete cleanup against deployment ownership.
- Claim the winning control ID, intent hash and cancellation outcome atomically against other
  supervised terminal outcomes before native stop; replays resume cleanup without another stop.
- Route the durable cancellation proof and recovery to the cancellation adapter. Delegate other provider
  control kinds to their existing ports only while configured, or refuse unsupported kinds.

## Testing plan

- Focused job-service tests cover missing and mismatched attachments, stale policy, revision changes
  inside the write fence, separate applied/verified transitions, acceptance recovery, custom non-provider
  control delegation, and explicit refusal when a terminal cancellation was never admitted.
- The agent-environments project integration test uses a file-backed job ledger, real supervised
  placement index, pinned receipt store, fake environment provider and issued credential. It loses
  the final receipt, reopens the authority and reconciles without a second cancellation.
  It interrupts dispatch after cancellation outcome admission, checks that renewal and new worker
  operations are denied while the lease remains present, and recovers cleanup from that admission.
  It also publishes a competing terminal outcome after the final job revision check and proves no native
  stop or cancellation receipt occurs and the completed outcome survives. The stacked successor
  composition carries the HTTP recovery cursor regression.
  A terminal job without a placement refuses its queued cancellation only after receipt and index
  absence are confirmed; both read faults preserve the queued control. A settled indexed failure
  without a recorded lease also confirms non-dispatch. Interrupting the placement-intent write
  after the index is acknowledged leaves proof unresolved until the no-acquisition marker and
  terminal settlement are acknowledged. A remaining unresolved lease write does not negate an
  independently confirmed failed settlement and absent stop marker; the stacked regression verifies
  that negative admission evidence without treating the lease write as resolved.

## Deployment plan

A trusted deployment factory for the opt-in job-service `:hosted` profile calls
`ai.miniforge.job-service.interface.hosted-cancellation/attach` on its usual HTTP composition options.
Pass the hosted authority and environment used by the runner, the original receipt-store pin,
the dedicated durable receipt store and
`:cancellation-ports! ai.miniforge.job-runner-environment.interface.cancellation/ports`.
The runner must use supervised placement. Its existing deployment write fence must serialize
against replacement claims and policy-revision publication across deployment owners. The deployment also supplies target
confirmation,
the recovery candidate source and authorization. Pass the resulting options to the usual HTTP composition.

The existing deployment fence covers provider execution and proof recovery, including cleanup waits.
The HTTP lifecycle serializes durable writes through its shared lock, so slow Kubernetes provider calls
can delay unrelated submissions, claims and controls (the configured namespace deletion wait is 120
seconds, with the provider command deadline and retries also relevant). Before live multi-tenant
qualification, exercise unrelated job progress during provider outages, and introduce a separate
durable provider-work claim if necessary. The claim must preserve exact lease/control identity and
current deployment ownership around dispatch and proof publication. This redesign remains under #2515.
Before switching from a different cancellation adapter or receipt store, finish reconciling all
previous cancellations, including applied controls awaiting verification. Keep the original pinned
receipt store for the hosted adapter across restarts.

The opt-in applies to deployments whose active provider-backed cancellations use supervised hosted
placements with checkpoint successor continuation disabled. Successor cancellation requires a separate
authority fence that prevents later reservations, and distinct root-job and worker-attempt identities.
Pre-attachment cancellation and resource qualification outside the attached placement
remain under #2515. The synthetic test does not establish process-tree termination, live EKS/cluster
fault recovery, access lease expiry, or cross-controller cleanup timing.

## Related issues and PRs

- Refs #2515.
- Depends on merged #3110 and #3111 and prerequisites #3126 (generic routing) and #3127 (exact stop admission), and
  #3130 (durable worker authority stop guard).
- Base branch: `main` before merge; stacked on #3126 during review.

## Checklist

- [x] Focused synthetic unit and integration tests pass.
- [x] Adversarial and rules reviews complete.
- [x] Normal pre-commit checks pass.
