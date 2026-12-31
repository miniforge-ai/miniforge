<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Connect local create to the lease controller

## Overview

Connect the standalone create worker to the stored environment
controller. The adapter has API surface class 1.

## Motivation

A worker can lose the reply to a successful acquisition. A second
launch risks duplicate resources. The controller can instead observe
the first lease for the exact grant and request.

## Changes in Detail

Check the target, tenant, principal and shared-kernel request before
handoff. Pin the lease store and reopen the grant under the service
lock. Release the lock before waiting. Match the returned lease to a
separate read of the first acquisition. Preserve uncertainty unless
the controller confirms a refusal before reservation.

Recovery only observes. An acquired lease does not establish readiness,
execution authority or the result of cleanup.

## Testing Plan

Use the stored controller and a deterministic provider. Drop the
response, revoke the grant and recover under the original identity.
Withhold journal access and retry. Substitute the lease store between
validation and launch. Test explicit refusal, malformed results,
interruption and a fatal store failure.

## Deployment Plan

Install only with a qualified local target, protected grant directory,
pinned lease store and verified acting context. Use one authority lock
for the operator service and the worker. Keep a read-only recovery
path after access withdrawal. To roll back, drain new work and retain
all grant, lease, effect and journal state for reconciliation. This
adapter does not register a provider or start a listener.

## Related Issues/PRs

- [Local Sandbox service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Initial acquisition](https://github.com/miniforge-ai/miniforge/pull/3753)
- [Lease recovery](https://github.com/miniforge-ai/miniforge/pull/3752)

## Checklist

- [x] Check the original grant and store.
- [x] Separate handoff from observation.
- [x] Recover without another launch.
