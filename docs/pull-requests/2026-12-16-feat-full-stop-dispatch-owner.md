<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(execution-grant): guard launch with the exact retained attempt

## Overview

Read the active run record while excluding publication and require a match on workflow UUID, verified identity digest,
attempt UUID and positive fence generation. No live infrastructure is involved.

## Motivation

A read followed by an unlocked launch can cross a committed ownership transfer or full stop. A valid historical
identity, an older generation, and the current grant are each insufficient on their own.

## Changes in detail

Only an exact active owner may prepare a handoff. The trusted controller supplies an authenticated owner and
one shared stop ref for the run. It rechecks current policy, grant and revocation during preparation, then returns
a zero-argument handoff. The coordinator checks the stop ref again at claim. No response wait occurs under the lock.
The provider must retain actual submission evidence even if cleanup fails.

This is the storage boundary, not authorization of an owner map or the higher-level OPSV runtime binding.

## Testing plan

Check malformed inputs, mismatches in every owner field, unowned and stopped records, and a local stop between
preparation and claim. Race real storage workers against launch, then transfer ownership, stop the run and
reopen the store on both runtimes. Run both dispatch suites in the native Linux lock job as well as on Darwin.

## Deployment plan

No live rollout. Follow the offline writer upgrade procedure in #3112 before enabling guarded dispatch.

## Related PRs

Depends on #3140 (the replacement for #3093) and the launch coordinator in #3085.

## Checklist

- [ ] Confirm native launch, transfer and stop races on both runtimes.
- [ ] Require CI and both current-head reviews before merge.
