<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(worker-model): dispatch a prepared Codex model effect

## Overview

First application slice of #2509. Execute a prepared text-model request
for one pinned native Codex profile inside trusted Miniforge.

## Layer

Application. Reuses the agent-worker binding from #2453 and the existing
effect transaction and execution grant components.

## Changes in Detail

- Authenticate transport credentials for the worker model audience. Match
  the pinned profile, worker binding and input digest against a signed
  durable spend effect. Require a live grant scoped to its exact effect ID.
- Check destination, policy and context through the trusted policy callback,
  then recheck the current lease and invocation grant before dispatch.
- Keep provider credentials in the trusted adapter. Persist the provider
  receipt ID when reported and retain unknown outcomes after an uncertain
  provider response. The effect store prevents a repeated dispatch.
- Refuse caller-supplied authority fields and grants with token or cost
  ceilings that this slice cannot enforce.

## Testing Plan

Run `clojure -M:poly test brick:worker-model`. The fixture signs and stores a
real spend proposal in a temporary directory and uses synthetic identities,
a reference policy callback, and a recording provider. It checks exact
dispatch, evidence, stale authority, unavailable policy, and replay.

## Deployment Plan

The brick is opt-in. A deployment must supply workload authentication,
current lease and grant lookups, a live policy callback and a trusted model
adapter. The sandbox-facing Codex HTTP adapter, content-label policy and
qualification of the selected native runtime are follow-up work for #2509
and #2510.
