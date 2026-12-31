<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(phase-opsv): hand off native inert-load creation

## Overview

Use the one-shot provider handoff for the native creation of an inert
load Pod. This is an API surface class 1 (internal EDN) change.

## Motivation

The admission callback should cover submission, not the potentially
slow response read. While observing the result, the supervisor still
needs to know that the owned effect has not settled.

## Changes in detail

Keep the existing exact authorization and POST body, and require the
same HTTP 201 receipt with the Pod UID and preserved scheduling gate.
Count the full durable transaction through final audit. Distinguish
known non-submission from uncertainty after launch without retrying.
Recheck the exact stored grant, its expiry and both stop fences after
HTTP preparation. The host supplies the opaque control handle, never
the serialized request. Loss of authority here sends no POST.

Pod creation and replica trials share the Kubernetes handoff. It holds
any JVM `Error` from submission or response handling in memory.
The transaction records and audits `unknown-outcome` and attempts
grant revocation. The caller then receives
the original error. Ordinary I/O failures still return an anomaly. Cleanup
diagnostics identify the unconfirmed step without guessing which step failed first.

## Testing plan

Use mock transports on Babashka and Java 21. Check admission release
before observation, accounting across stop, exact creation, refusals,
and ambiguous results. A valid Pod with HTTP 200 or a 201 receipt without
the gate must leave a durable unknown outcome after exactly one POST.
Inject fatal permit failures before start, after a nil start and after
submission. Refuse each final write in turn. Keep the durable claim for
reconciliation and report the unconfirmed write without provider data.
Verify the audit history, grant revocation and original error.
Inject an I/O exception and a JVM error at both transport boundaries.
Check that only the errors escape and replay cannot send a second request.

## Deployment plan

PR #3146 merged. This PR now targets `main`. Verify the shared handoff,
all CI checks and both current-head reviews before merge.
No deployment or configuration change is required.
Nothing here releases a scheduling gate, enables a live experiment,
or claims durable full-stop or restart support.

## Related issues and PRs

Depends on [#3146: replica handoff and accounting](https://github.com/miniforge-ai/miniforge/pull/3146)

## Checklist

- [x] Verify both runtimes and normal local gates.
- [ ] Pass hosted CI and both reviews on the final target.
