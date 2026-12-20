<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# feat(phase-opsv): fence native grant issuance at the retained attempt

## Overview

The trusted host registers one authenticated attempt against a live qualified store. Native grant issuance
checks the same owner again. Neither an ordinary local registration nor a previously active generation suffices.

## Motivation

Cancellation and full stop have different consequences. Cancellation stops forward work but still allows
separately authorized recovery. Full stop must block both, including work already waiting to start.

## Changes in detail

An opaque control holds the verified owner, root and two one-way stop signals. Callers never supply a stop
signal or choose a path in a request. Each code-owned path shares its signal across every call for the run.

- Child cancellation, failed forward work and recovery preparation close forward admission. A supervisor
  closes all forward signals in one transaction before starting any cleanup.
- After authorization, the local fence checks the registered UUID and identity digest.
  It closes both signals together. The supervisor rejects re-registration even after retirement.
  It performs no cleanup I/O. Retirement closes outstanding tickets without reopening an old handle.
- Independent recovery still checks the active owner before issuing outside the forward grant bag.
  The issuer and registration rules for exact authority remain in force.
- After a lost reply, the same supervisor can recover the registered control for
  the authenticated owner, live root and directory. Recovery issuance counts as
  active work until registration finishes. Every outstanding grant blocks retirement.
  The caller holds the grant through proposal, audit and completion. The supervisor retries unconfirmed revocations.

This local fence does not authenticate the operator, persist full stop, terminate a runtime, or reconcile an
external request. Other controllers and restarts need the durable stop. Issuance is not permission to submit:
the native handoff must separately check current ownership and live policy immediately before transport.

## Testing plan

Check identity mismatch, sibling isolation, retirement, cancellation during preparation and closure before
cleanup. Exercise simulated native forward and recovery issuance with stale, stopped and missing owners.
Race a full stop and retirement against grant publication on a qualified local fixture. Use the actual
coordinator, attempt record, supervisor and grant store. Hold only the publication callback. Verify that
the late grant is revoked, retirement cannot succeed early and the simulated provider receives no PATCH.
Run this race on Linux x86-64 and ARM64 in the native storage checks.
Run the existing supervisor, replica, load and baseline restoration suites on Babashka and Java.

## Deployment plan

No rollout. The controller must maintain one supervisor per host stop domain, hold the qualified root through
cleanup, authorize full stop independently and retain unresolved outcomes. Keep experiments off by default.
Follow #3112's offline upgrade rules before enabling any guarded writer.

## Related PRs

Depends on #3094 and the coordinator in #3085. The native request handoff series continues in #3146.

## Checklist

Require CI and both current-head reviews before merge.
