<!--
  Title: Miniforge.ai
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(phase-opsv): recheck staging authority at transport launch

## Overview

Bind each staging write to the retained attempt at the point where it can
start. This is a class 1 internal API change.

## Motivation

An attempt can lose authority while a request is being prepared. A stop
must prevent later writes, but it cannot recall an already submitted request.
Waiting for the response must not block the stop.

## Changes in Detail

Use the launch coordinator for forward writes and separately authorized
baseline recovery. Recheck the grant, policy snapshot and local binding
inside the launch decision. Hand the caller a pending response at most once.
Dispose of late handles and preserve uncertainty if submission cannot be ruled out.

An interruption while preparing or observing restoration used to leave
the journal at committing even after the transaction had settled. Defer
restoring the caller's interrupt until settlement, audit and grant cleanup.
If preparation returns normally with the caller already interrupted, refuse
before queuing a permit. The sender cannot see the caller's interrupt flag.

Reconstruction returns a launch function. If reconstruction raises a JVM
error, record a confirmed refusal and revoke the grant before rethrowing.
Invoke the launch outside that handler: a throwing start may have sent
the request and must not be recorded as a refusal.

Final authorization runs on the sender. Transfer fatal failures from both
preparation and the permit back to the caller, without publishing the error
or failing the sender. If reconstruction is interrupted, record a refusal
and restore the interrupt after settlement and grant cleanup.

## Testing Plan

Exercise late completion, refusal, authority changes and a real durable stop
during response observation. Inject interruptions before, during and after
submission. Check the durable outcome, audit sequence and grant revocation.
Combine a fatal start with a worker exit I/O failure. The caller must
receive the original error, the public reply must report uncertainty,
and the sender must still accept the next authorized turn.

Run both replica trial and baseline restoration through the durable
coordinator. Have the sender interrupt the waiting caller before the claim
and after simulated submission. Expect zero writes and a failed transaction
before the claim, or one write, an unknown outcome and disposal of the late
handle after submission. Check interrupt restoration, persisted state, audit
order and grant revocation before releasing the fixture.

Repeat the launch faults with an I/O wrapper around the original error or
interrupt. Resolve critical causes before the owning stage classifies the
failure. Ordinary I/O failures retain their existing handling. An error
before submission must not turn into an unknown outcome, and a possible
submission must not turn into a definite refusal.

## Deployment Plan

No live changes or experiment activation. No proof of workload termination,
recovered baseline, or authority for permanent application.

## Related Issues/PRs

Builds on [#3158](https://github.com/miniforge-ai/miniforge/pull/3158)
and [#3075](https://github.com/miniforge-ai/miniforge/pull/3075).
[#2499](https://github.com/miniforge-ai/miniforge/pull/2499) uses this
same path for owned-load recovery.

## Checklist

- [ ] Validate both runtimes on the final parent.
- [ ] Pass standards review, CI and both reviews on the signed head.
