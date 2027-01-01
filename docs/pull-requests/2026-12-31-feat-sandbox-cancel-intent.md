<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Record a cancellation request

## Overview

Record the operator’s intent to cancel a local create, reset or clone
by operation UUID before or after allocation. This internal lifecycle
interface has API surface class 1.

## Motivation

The operator can lose the reply before learning the environment ID.
A retry must recover the same cancellation under current read access.
The worker still needs a separate signal that containment succeeded.

## Changes in Detail

Bind the authenticated tenant, principal, session, caller, key, operation
and requested revision. Check read access before reporting a conflict.
Verify the current signed journal and require a fresh control decision
for a new request. Recheck the journal and service lock before writing.
Keep the caller’s key and the target in one signed tenant register and
confirm the exact replacement on disk before returning a reference.
Refuse new requests when the configured capacity is exhausted.

Gate create preparation, dispatch and publication on the same register.
After a late acquisition, retain the signed observation for recovery
and require containment before any further progress. Never publish a
seeding transition for an allocation that lost the race.

## Testing Plan

Simulate a lost reply after durable publication. Reopen the store and
recover the original reference after withdrawal of control. Withdraw
read access and check refusal. Try a changed revision, foreign tenant,
busy store, stale clock, missing register, altered record and copied
register. Release the authority lock during the control check. Reject
terminal and cleanup operations. Exercise cancellation before claim,
before launch and during observation. Check the number of launches
and recover the exact late lease without another submission.

## Deployment Plan

Keep the public route disabled. Initialize the register once on a fresh
installation under the authority lock. Never initialize on recovery.
Before enabling a worker, hold the same lock through each dispatch and
completion decision. Only a clear register permits the next checks.
Stop further work on cancellation and reconcile a late allocation
under independent cleanup authority. Preserve existing environments.
Publish the cancellation operation and its events before exposing
a client route. Acceptance alone cannot confirm containment.

To roll back, pause dispatch and preserve both records for recovery.
A worker unaware of the register cannot safely resume pending work.

## Related Issues/PRs

- [Sandbox delivery](https://github.com/miniforge-ai/miniforge/issues/3162)
- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)

## Checklist

- [x] Verify tenant, operation, revision and authority.
- [x] Recover a lost reply without repeating the request.
- [x] Separate acceptance from containment.
