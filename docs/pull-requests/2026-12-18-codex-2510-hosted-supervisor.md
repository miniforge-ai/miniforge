<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: supervise hosted native jobs and recover running attempts

## Overview

The hosted job service can dispatch recovery of an already running attempt
through the same bounded runner queue. The environment runner holds a
host-owned run lock across claim, worker operations, acceptance and cleanup.
It renews the active turn's short-lived bearer while the trusted workflow is
running.

## Motivation

PR #3098 made native submission and credential operations durable. A service
restart also needs to reenter the original job's workflow without creating
another attempt or leaving its credential and cleanup obligations unmanaged.

## Layer

Application and service adapter integration, built on the worker and hosting
ports from #3090 and #3098.

## Changes in Detail

- The recovery candidate source can return a full stored scope and run ID
  with `:running? true`. The service rechecks current recovery authority at
  enqueue and execution. The original attempt retains its outcome fencing.
- The optional hosted `:recover-plan!` port must load the original admitted
  plan from trusted deployment state. It receives the loaded workflow, run
  ID, submitted inputs, requested resources, attempt and retained placement.
  Recovery uses an immutable run/attempt index published before the placement
  intent. That index retains the tagged request and configuration, prompt and
  launch digests;
  lookup reads only the exact placement phases and avoids scanning settled
  history. The adopted attempt and original plan must match before dispatch.
  An attached lease with a positively absent launch reservation is cleaned
  before the attempt fails. An expired request with no reservation is fenced
  by a no-workload tombstone under the same compare-and-set key used by
  acquisition. A concurrent reservation takes the normal verified cleanup
  path. A new expired placement can be fenced on a previously released key
  without replacing old lease evidence. A stale reservation is reconciled
  against the provider first and a confirmed absent workload also fences
  stale-clock retries. Reserving the same unexpired placement again invalidates
  its earlier absence evidence atomically. An existing absence receipt can
  be fenced on expiry while retaining a different active generation. Fence
  publication or provider reconciliation errors defer settlement to a later
  pass.
- The same host-owned run lock covers normal execution and replay. A
  supervisor reopens the original placement, reattaches the pinned worker,
  and invokes the trusted workflow. That workflow reconciles its own
  acceptance and effect state by original job and attempt.
- A definitive outcome is retained before cleanup. The runner retries
  withdrawal/release from that record and can finish the job after losing the
  previous final-state acknowledgment. If an outcome publication was
  interrupted, recovery confirms its original fenced value before evaluating
  expiry or cleanup. An interrupted launch publication is reconciled from
  its exact pinned payload before attempting session recovery. Terminal and
  expired placements can be cleaned even if the original workflow cannot
  load. Initial-loader failure before placement ends the claimed attempt
  with a failed outcome. An unresolved or still-running native status
  remains pending for another pass.
- The supervisor renews immediately on entry for both fresh and recovered
  sessions and on acknowledgment of each later turn. A renewal task then
  runs at one third of the configured
  credential lifetime. Renewal of the active session uses the
  existing lease, grant and credential fences. Expired or revoked bearers
  remain refused. Active renewal reads the acknowledged session without
  taking its operation lock and rechecks the selected digest at authorization.
  The renewal task continues through final native status inspection and
  stops on exit, preserving interrupt status and terminal publication and
  cleanup.

## Testing Plan

Focused tests exercise a reopened placement and repeated final-outcome
recovery, exclusive ownership, a real retained bearer across its original
expiry under a controlled clock, and the service's repeated running-candidate
pass and exact-attempt reauthorization.

- Final focused recovery, placement, job-service execution, JobRunner port
  and worker model suites passed 71 tests and 699 assertions after the review fixes.
- Hosted service lifecycle integration passed 18 tests and 70 assertions.
- Environment lease, controller, reconcile, lifecycle and ledger-lifecycle
  suites passed 51 tests and 189 assertions.
- Review regressions cover interrupted index and intent publication,
  unrelated-run cleanup without enumeration, completed and cancelled
  outcome recovery after expiry, fenced pre-reservation abandonment with
  stale-clock and replacement controls, and initial attempt mismatch.
  Further regressions cover older released generations, lost reservations
  with and without an observed provider
  workload, interrupted launch publication, and terminal cleanup when the
  workflow loader is unavailable. The fourth review adds retry before expiry,
  unresolved native status and delayed fresh-session handoff. The fifth review
  covers a failed abandonment publication with prior absence evidence and
  an unavailable provider reconciliation. The sixth review covers renewal
  during blocked native inspection and cancellation during blocked renewal.
  The seventh review covers delayed second-turn acknowledgment and renewal
  through the final native status read. The final review follow-up covers
  nonfatal initial-loader errors before placement.
- A broader local runner run hit cold readiness timeouts. Isolated reruns
  of the affected readiness tests passed 2 tests and 21 assertions. The
  sixth-review broad rerun hit conformance timing/readiness failures. An
  isolated conformance rerun passed all 15 assertions, followed by the
  clean full focused run.
- CI and current-head review cover the final PR.

## Deployment Plan

Use the opt-in hosted profile. The trusted deployment supplies the running
candidate source and durable plan reconstruction port together with its
existing ownership and readiness probes. Configure the recovery interval
and queue capacity to let an interrupted live attempt reenter before its
credential deadline. Drain pre-upgrade supervisors before
enabling recovery, since prior versions did not hold the new run owner lock.
The workflow must reconcile the original business acceptance and governed
effects on reentry. The live native target, provider fault induction, portable
fresh-worker checkpoints and full pilot qualification retain their own gates.

## Related Issues/PRs

- #2510, #2508 and #2515.
- #3090 and #3098.

## Checklist

- [x] Keep the existing default runner and service contract compatible.
- [x] Add hosted and service recovery and renewal tests.
- [x] Run the focused local regressions.
- [ ] Complete CI validation.
- [ ] Complete the current-head review.
