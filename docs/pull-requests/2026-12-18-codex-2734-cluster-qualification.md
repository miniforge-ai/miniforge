<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: owner-run cluster confinement and TCP egress qualification

## Overview

Add a cluster-scoped qualification command to the opt-in agent-environments project.
It records the existing confinement and egress fixture results through the
qualification gate, with one row per check and explicit target and adapter provenance.
API surface class 1, EDN configuration with a machine-readable qualification report.

## Motivation

Issue #2734 calls for an owner-run command and repeatable evidence.
The cluster's provider account and sandbox network now have independent
conformance fixtures. The command joins their results for an explicitly named target.

## Layer

Adapter. The command composes the Kubernetes and agent-environment interfaces
with the qualification interface. All remain directed dependencies on existing bricks.

## Changes in Detail

1. Require an explicit provider kubeconfig, context, and expected API server.
   The command resolves and pins the endpoint and TLS name before invoking fixtures.
2. Run the refusal fixture once, and the egress fixture at every configured isolation level.
3. Declare all expected fixture check ids in the gate.
   Missing results are unrun. Missing scopes, duplicate or unknown fixture check ids fail their inventory row.
4. Record fixture outcomes and target/adapter provenance in the report.
   The configuration and fixtures are hashed by the qualification component.
   Runtime exception text, receiver addresses and raw permission results stay out of rows.
5. The command is available under the project's integration alias.
   Its scope is the cluster confinement and TCP egress checks.
   Ledger qualification requires the durable-state adapter's own target factory and
   second-identity hook.

## Testing Plan

- Script the provider account boundary and exercise endpoint mismatch and pinning.
- Confirm every isolation contributes to the egress result.
- Verify missing and unknown results cannot qualify the target.
- Write an EDN/JSON qualification report using injected build evidence and synthetic results.
- Run the command with invalid configuration to verify its failure report and exit code.
- The targeted harness suite passes 10 tests and 39 assertions. The full opt-in
  agent-environments integration suite passes 49 tests and 333 assertions on
  the landed prerequisites. Polylith structure passes.
- A live owner cluster is required to qualify a real target; this PR supplies
  the command and scripted regression evidence.

## Deployment Plan

Run against a cluster already configured by its owner. The command uses the
provider account and the owner's TCP receivers. It produces qualification evidence
under the output directory, with the build identity taken from the repository root.

## Related Issues/PRs

- #2734
- #2991, #3013 (prerequisites)
- #3028 (ledger conformance fixture)

## Checklist

- [x] Scoped gate and command implemented
- [x] Synthetic regression tests
- [x] Qualification report and command exit behavior verified
