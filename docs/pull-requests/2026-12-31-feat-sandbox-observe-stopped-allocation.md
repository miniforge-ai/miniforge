<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Confirm removal of a cancelled allocation

## Overview

A trusted local worker can verify absence after a cancelled create
acquires a workload. The private result binds the observation to the
original installation, principal, operation and lease.

## Motivation

A provider may finish an accepted request after the operator asks to
stop. The cancellation register cannot establish whether a namespace,
runtime sandbox, container or volume remains.

## Changes in Detail

Reopen the worker under operation ownership outside the service lock.
Confirm the stop before recovery and again under the lock. Look up
the protected placement by operation. Require a fresh challenge and a
complete inventory of the same allocation. Confirm the placement
again before returning the observation.

## Testing Plan

Cancel during provider observation. Change the operation, owner,
installation, lease, workload and challenge. Leave a volume behind,
lose the service lock and replace the placement during inventory.
Reopen the stores and check that repeated calls use fresh challenges
without repeating acquisition or changing the operation history.

## Deployment Plan

Use the original acting context, a read-only recovery probe and trusted
inventory and placement sources under the service lock. Run this check
after separately authorized cleanup. Retain the placement through
reconciliation. Keep the report private and retain retry debt whenever
the result is missing. The caller still owns durable publication and
terminal transitions. No route or automatic effect is enabled here.

For rollback stop the observer and retain the placement, worker and
cancellation records. Keep access closed pending independent inspection.

## Related Issues/PRs

- [Local lifecycle](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Removal inventory](https://github.com/miniforge-ai/miniforge/pull/3754)
- [Cancellation](https://github.com/miniforge-ai/miniforge/pull/3791)

## Checklist

- [x] Check original ownership independently of current placement.
- [x] Withhold confirmation on residue or an uncertain access state.
- [x] Leave cleanup and access under separate authority.
