<!--
  Title: Miniforge.ai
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

Only an exact active owner can enter the synchronous callback. The trusted controller supplies an authenticated
owner and must recheck current policy, grant and revocation before transport submission. The callback never waits
for a provider response. The provider handoff retains actual submission evidence even if cleanup fails.

This is the storage boundary, not authorization of an owner map or the higher-level OPSV runtime binding.

## Testing plan

Exercise malformed owner inputs, mismatches in every field, unowned and stopped records. Exercise real storage
workers attempting transfer and stop during a launch, then transfer, stop and reopen the store on both runtimes.
