<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Admit cancellation through the enrolled local service

## Overview

Connect the class 2 client and the local service to the cancellation
register. Install cancellation explicitly, with status and events.

## Motivation

A caller may lose a reply during withdrawal. Recover the original
operation by its idempotency key. Keep reads available to an authorized
caller after removal of a provisioning profile.

## Changes in Detail

Check the enrolled session, tenant, principal and current policy under
the service fence. Require read access on the target before checking
control. Record a distinct operation for the accepted intent and bind
its replay to current access. Prevent cancellation of a cancellation.

Keep the service's existing defaults. Require a separate explicit
registration to offer cancellation. Acceptance says only that the
service recorded an intent. Read both histories before reconciling.

## Testing Plan

Withhold access, deny control and return an outdated decision. Simulate
a lost response, withdraw control and retry an identical request.
Confirm both reads and a stable ID. Withdraw read access and verify
that a replay and a nested request conceal the operation.

## Deployment Plan

Leave the route disabled until stop checks cover all dispatch paths,
late work and containment. Register visibility and control callbacks
using the current session under the same fence. On rollback withdraw
the route, preserve both histories and reconcile outstanding stops.
Never authorize another dispatch from a missing response.

## Related Issues/PRs

- [Local lifecycle](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Cancellation admission](https://github.com/miniforge-ai/miniforge/pull/3794)

## Checklist

- [x] Confirm the same reference after losing an acceptance.
- [x] Recheck visibility for both status and events.
- [x] Keep cancellation independent of profile selection.
