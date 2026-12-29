<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Inspect a standalone environment and check fenced intent

## Overview

API surface class 1 adds two trusted in-process functions. The standalone
service uses canonical UUID strings for its environment references.

## Motivation

A reader can see a revision without holding the lease. A holder can lose
access between inspection and dispatch. Recheck each new intent on the
actual object before allowing any effect.

## Changes in Detail

- Supply a current principal, session UUID, relationship snapshot, checker,
  clock and controller lookup. The protected row binds the object and
  revision to its holder, session, opaque lease reference and full lease.
- Confirm the object ID, reference, holder and session with the active
  controller lease and expiry. Sample time after confirmation. Signal
  authority outages with `:indeterminate`. Withhold both lease fields
  unless the complete binding still matches.
- For new decoded requests check discovery, action permission, revision
  and binding. Treat `:matched` as one prerequisite for dispatch.

## Testing Plan

Exercise all five fenced actions, reader and holder reconnects, withdrawal,
authority outages, changed targets, expiry during inspection and rotation
between inspection and dispatch. Run the opt-in and lifecycle suites.

## Deployment Plan

Keep the profile disabled by default. Authenticate, negotiate the snapshot
version and prevent caching. Hold a consistent view through delivery. For
writes check authorized replay first, then hold the commit fence through
dispatch. Enforce destination, dataset, policy, grant, budget and provider
checks separately. Roll back by removing these functions before wiring
consumers. There is no schema migration.

## Related Issues/PRs

- [Standalone service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Mutation reader](https://github.com/miniforge-ai/miniforge/pull/3481)
- [Inspection and reconnect](../../specs/normative/N5-delta-sandbox.md#inspection-and-reconnect)

## Checklist

- [x] Keep lease credentials out of responses.
- [x] Preserve independent release authority and default projects.
- [x] Defer live provider qualification to separate evidence.
