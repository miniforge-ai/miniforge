<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Bind recovery to the reserved provider

## Overview

The lease controller records an optional provider binding before
submission. This API surface class 1 change also extracts the staged
refusal contract from the Orders acquisition PR.

## Motivation

A worker may lose its reply before it records a namespace UID. A
replacement controller can see an empty namespace on a different
cluster. That observation cannot confirm the original cleanup.

## Changes in Detail

A provider implementing `RecoveryBinding` supplies an immutable digest
of its independently verified installation. The controller persists
that digest with the reservation. Missing and changed bindings block
reuse, stale reconciliation and orphan inspection. Existing providers
and entries without a binding continue using the legacy contract.

For bound entries, the controller checks `:authorize-recovery?` before
and after observation. The trusted callback receives the acting identity
and a scope containing the original request, generation, grant ID and
binding. Only an explicit true permits recovery. The host must serialize
changes in authority with observation and settlement. Keep cleanup
authority independent of the original launch grant.

A staged provider can report that it withheld a create. The controller
confirms the exact reservation transition before returning a definite
refusal. A lost submission response still requires reconciliation.

## Testing Plan

Try a different provider, a missing or malformed binding, missing
authority and revocation during the read. Reopen the file ledger with
a new controller. Check absence on the matching provider only after
independent approval. Exercise both stale settlement and orphan sweep.

## Deployment Plan

Upgrade every reader and writer of the lease ledger before enabling
bound providers. Protect the store against modification and rollback.
Keep provider identities stable. Do not migrate an old reservation by
guessing its installation. Preserve unresolved entries for independent
reconciliation. To roll back, stop new claims and use a compatible
controller until all bound entries and cleanup obligations are retired.
Never let older controllers reconcile a ledger with bound entries.

## Related Issues/PRs

- [Standalone lifecycle](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Orders acquisition](https://github.com/miniforge-ai/miniforge/pull/3803)

## Checklist

- [x] Check restart after a lost worker.
- [x] Require a separate recovery decision.
- [x] Keep uncertain submissions unresolved.
