<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# docs: hosting-target contract

## Overview

Adds `docs/architecture/hosting-target-contract.md`, the first deliverable
of #2734. It states what miniforge needs from whoever hosts it (cluster,
image registry, durable state, key custody, audit sink), the port that
reaches each need, the operations miniforge performs, and what a target
must grant and must refuse. It marks which parts exist on main and which
are planned, and lists the PRs that deliver the rest.

## Motivation

The 2026-12-10 boundary decision (recorded on #2439 and #2502) keeps cloud
accounts and their administration with their owners. Miniforge publishes
a contract and a conformance suite instead, and a target qualifies by its
adapters passing that suite. The ports and the suite need a written
contract to be built against.

## Changes in Detail

1. Cluster: the existing `EnvironmentProvider` port and Kubernetes
   adapter; the provider account's grants and the admission refusals that
   `provider-rbac.yaml` ships; #2743's pending pinning of runtime class
   and placement; egress enforced by the target and unrun until tested on
   its sandbox data path.
2. Image registry: a planned `RegistryScope` port issuing per-run
   credentials scoped to `<registry>/<tenant>/<run>/`, with revocation
   reporting `:applied` or `:uncertain`, and an in-cluster registry as the
   local adapter.
3. Durable state: the existing `LedgerStore` and mutable `ArtifactStore`
   ports, immutable publication through `artifact/publish!` (no port yet),
   and the shared conformance fixtures they lack.
4. Key custody: a planned `KeyCustody` port over #2269's runtime signing
   key.
5. Audit sink: a planned `AuditSink` port, with a hash-chained directory
   of create-only files as the local adapter. Its last receipt is also kept
   in miniforge's ledger, so deleting the newest records is detected.
6. The suite reports through the `qualification` component, where only a
   pass counts and each result names whose adapter it ran.

## Testing Plan

Documentation only. Every statement about current code was checked
against main at 008b938f0: the RBAC rules and both admission policies in
`provider-rbac.yaml`, the provider's kubectl operations and preflight
reasons, the protocol methods named, the adapters listed, the event-stream
sinks, and the qualification statuses.

## Deployment Plan

None.

## Related Issues/PRs

1. Part of #2734.
2. Boundary decision: #2439, #2502.
3. Cited: #2743 (provider account confinement), #2505 (tenant network
   boundaries), #2269 (runtime signing key).

## Checklist

- [x] Each need names its port, operations, grants and refusals
- [x] Existing and planned parts are marked
