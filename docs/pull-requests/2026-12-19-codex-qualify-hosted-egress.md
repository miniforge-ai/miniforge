<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test(agent-environments): qualify egress on hosted placements

## Overview

Exercise the provider's worker policy in the native test suite and the owner qualification gate.

## Motivation

A dedicated runtime by itself exercises the target's ordinary network rules.
The worker policy requires a placement identity.

## Changes in Detail

The hosted probe assigns distinct synthetic placements to four dedicated leases.
It checks the configured gateway and resolver ports and the owner's forbidden receivers.
The gate reports this scope alongside the ordinary scopes and requires each one to pass.
The native test installs access and runs the same probe as the provider.

## Testing Plan

Test distinct placement identities, ordinary requests, unrun results, cleanup and the native entry point.
The target owner must supply live packet evidence and runtime identity.

## Deployment Plan

Use the hosting contract to configure the dedicated runtime, worker endpoints and disposable receivers.
No production policy or shared room behavior changes.

## Related Issues/PRs

Base is main. Uses #3133. Related to #3141, #2510 and #2734.

## Checklist

- [x] Cover hosted and ordinary probes.
- [x] Document the remaining target evidence.
