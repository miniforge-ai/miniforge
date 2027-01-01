<!--
  Title: Miniforge.ai
  Author: Christopher Lester
  Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Inspect one delegated environment

## Overview

Provide a read-only client and delivery guard for the embedded Sandbox
agent session. API surface class 1. The local operator route stays human-only.

## Motivation

An agent needs its own read decision. Reusing an operator credential could
disclose the operator's lease identifiers or other environments.

## Changes in Detail

Pass an authenticated recipient and an independently approved scope to
`inspection/bind`. Pin the installation, delegation, tenant, project,
environment, complete controller lease, human owner and owner session.
The recipient has kind `:agent-instance` and distinct principal and session
UUIDs. Only `:sandbox/read` is supported. Keep these inputs private.

Supply the service's shared reentrant lock, trusted clock, current relation
checker and authoritative `:current!` lookup. Under the lock the lookup
must verify the requested delegation and its ancestry and both sessions. Check
approval, live lease, deployment and data policy and stop state.
Return nil on doubt. Return the verified `:scope`, authenticated
`:agent` and `:operator`, current `:snapshot`, stored `:row` with display
fields cleared for this recipient and `:until` bounding every decision.
The binding issues no grants and accepts no decisions from tool arguments.

Pass `:client!` to `session/open`. For each bounded input call `:guard!`
with the same recipient and a synchronous function of `current?`. Check
it before handling and immediately before delivery under the lock. Return
true only after success. Close on failure or exception. Bound I/O separately.
Authenticate again and create a new binding on reconnect.

## Testing Plan

Exercise the protocol with a real relation checker, simulated session
authority and a stored environment fixture. Deny a second session, revoked
assignments, stale leases, expiry and changed targets. Check withdrawal
before delivery and lock release on exceptions. Compare the projection
with the operator view without exposing the holder's lease identifiers.

## Deployment Plan

Embedding remains opt-in. No endpoint, host command or Jobs change ships
here. Roll back by draining the sessions and removing the binding.

## Related Issues/PRs

- [Agent tools](https://github.com/miniforge-ai/miniforge/issues/3169)
- [Embedded session](https://github.com/miniforge-ai/miniforge/pull/3818)

## Checklist

- [x] Check both principals against the same stored object.
- [x] Refuse commands outside the approved read.
- [x] Recheck authority through delivery.
