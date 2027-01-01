<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Require authority to recover a recorded lease

## Overview

Check the stored provider binding when a worker restarts after the
controller records the first lease. API surface class 1.

## Motivation

A worker can stop before it records the result of a successful create.
A replacement provider may see the same namespace and generation.
The service needs to confirm the installation and recovery decision
before advancing the operation to seeding.

## Changes in Detail

The immediate observer checks the handle issued by its worker,
the original request, grant and first generation. The restart probe
uses the independent recovery callback. Both observations check the
persisted binding and require the original ledger row to remain current.
Unbound providers can continue to observe legacy unbound entries.

## Testing Plan

Drop the worker reply after recording the lease. Withdraw the original
grant. Reopen the file stores and try an unbound provider, changed
binding, absent decision and a decision withdrawn during the read.
Check the journal stays at provisioning. Recover under the original
binding with an independent decision and verify a single transition
to seeding. Refuse a handle presented to another worker.

## Deployment Plan

Keep the immediate handle private to its synchronous worker. Never
persist it or use it to resume work. For recovery supply the original
provider installation and a trusted `:authorize-recovery?` on the
runtime passed to `acquisition/attach`. Protect the store and serialize
authority changes through reconciliation. Verify the acting identity,
binding, request, generation and original grant ID. Do not infer
permission to run commands or seed from a recovery result.

Upgrade all readers before enabling bound providers. For rollback
stop admission and retain compatible observers until all outstanding
operations have settled. Keep ambiguous effects and cleanup records.

## Related Issues/PRs

- [Standalone service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Reservation binding](https://github.com/miniforge-ai/miniforge/pull/3821)
- [Orders acquisition](https://github.com/miniforge-ai/miniforge/pull/3803)

## Checklist

- [x] Exercise the restart path with the file ledger.
- [x] Check current authority on both sides of observation.
- [x] Preserve unresolved effects on denial.
