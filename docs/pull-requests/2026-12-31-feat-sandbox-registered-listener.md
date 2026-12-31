<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Serve the enrolled operator on the installed socket

## Overview

Start the private local listener from a confirmed session registration.
This adapter has API surface class 1.

## Motivation

The host and the operator must use the same protected installation.
Reopening a listener must preserve revocation and the original session.

## Changes in Detail

Confirm the registration and current authority under the service lock.
Use its socket path, request and response bounds, and timeout. Let the
supervisor control readiness, draining, backlog and polling. Reopen the
registration for each connection. Support a read service without a
qualified profile. Only advertise shared kernel when separately qualified.

## Testing Plan

Connect to a temporary Unix socket with the enrolled client. Start
twice from the same registration. Withdraw the session under its lock.
Confirm the next request cannot reach the route and restart fails.
Try a missing record, a changed limit, a different profile, unavailable
authority and attempts to replace the installation from listener controls.

## Deployment Plan

Require separate operator enrollment and a protected installation root.
Use one authority lock and one listener. Install only independently
authorized routes. Keep the profile list empty without qualification.
To roll back, drain the listener under its lock and wait for shutdown.
Retain signed registrations and withdrawal records. Listener shutdown
does not release a lease.

## Related Issues/PRs

- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Session registry](https://github.com/miniforge-ai/miniforge/pull/3767)
- [Local listener](https://github.com/miniforge-ai/miniforge/pull/3755)

## Checklist

- [x] Use the configured bounds and operator endpoint.
- [x] Recheck the registration on new connections.
- [x] Refuse restart after withdrawal.
