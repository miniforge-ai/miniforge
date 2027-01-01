<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Confirm a delegated decision at commit

## Overview

Check a pending standalone execution against the original reservation
and current authority under the service lock. API surface class 1.

## Motivation

A reservation can outlive a grant, relationship or lease. A worker must
also distinguish the approved agent session from a second session with
the same principal and display name.

## Changes in Detail

Use `interface.delegated/target-digest` to bind the exact access window
target to the scope's lease digest before approval. Use the existing
`execution-allocation` to obtain the pool and claim. The independent
operator approves the transaction identified by the claim's intent.
Persist that identity and the original request before queuing work.

At commit supply `confirm!` with the authenticated context, including
the recomputed request, operation, task and attempt. Provide the original
`:expected-intent`, the pinned file store in `:reservations`, the shared
`:fence`, the trusted `:clock` and the current relationship `:checker`.
Supply `:confirm-active!` from the owner's armed withdrawal window.

The host's `:current!` takes the context. It must verify the root and
child grants and the independent approval against protected records.
Return the following fields only for a live, authorized request.

- `:root`, `:child` and `:approval` hold the verified records.
- `:operator` and `:agent` identify the authenticated principals.
- `:target` and `:object` identify the exact access window and stored
  environment. This profile requires the approving owner to be its creator.
- `:snapshot` contains the current assignments and controller bindings.
  `:policy` is the current approved policy digest.
- `:authorized?` must be true after checking current sessions, operator
  permission to delegate, stop state, isolation, data and deployment
  restrictions. `:until` bounds those decisions and their freshness.

Any missing confirmation withholds permission. Both actors need current
execution access on the stored object. Reconfirm the reservation and
authority after the controller read. Only the freshness deadline may change.
Keep both deadlines so a refresh can shorten the decision but cannot
extend it. Use the earliest applicable expiry
for the current admission attempt only.

## Testing Plan

Use a real file ledger, the relation checker and simulated live authority
and lease observations. Remove a permission or change the actor, session,
object, generation, attempt, controller, policy or intent. Revoke the
parent or reach expiry during observation. Reopen the reservation store,
check an allowed decision, settle the claim and require refusal.

## Deployment Plan

Keep this internal. Hold the same fence across authority, reservation,
lease changes and the conditional handoff. The host must still establish
durable effect ownership, check the deadline at commit, fence the provider
and reconcile unknown outcomes. This check issues no grant, executes
nothing and enables no route. Keep delegated provisioning disabled.
For rollback stop new decisions, retain reservations and reconcile
outstanding work before independent settlement.

## Related Issues/PRs

- [Current Sandbox authority](https://github.com/miniforge-ai/miniforge/issues/3165)
- [Execution reservations](https://github.com/miniforge-ai/miniforge/pull/3506)
- [Active lease observation](https://github.com/miniforge-ai/miniforge/pull/3814)

## Checklist

- [x] Check the operator and recipient independently.
- [x] Refuse unconfirmed reservations and changed targets.
- [x] Preserve the existing issuer and cleanup paths.
