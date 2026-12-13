<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test(agent-environment-kubernetes): preflight through a tunnel reaches the runtime and node checks

## Overview

Closes #2637. PR #2708 (merged) fixed the bug: the provider now pins each operation to both the
API server URL and the TLS hostname its context names. Its tests cover reading the endpoint,
kubectl pinning both values, and every provider call keeping the hostname. The issue also asked for
a preflight test in the tunneled case, showing preflight reaches its runtime and node checks. This PR
adds that test.

API surface class: none (test only).

## Layer

Test only, in the `agent-environment-kubernetes` component. Base branch: `main`.

## Motivation

A kubeconfig can dial a local port-forward or tunnel as its `server` and name the API server
certificate's hostname in `tls-server-name`. Before #2708, preflight dropped the hostname, so
the certificate check failed and preflight stopped at `cluster-unreachable`. No test exercised
preflight itself in that case.

## Changes in Detail

1. `provider_test.clj` gains `tunneled-runner`: kubectl whose context dials a given server and,
   when a hostname is given, verifies the certificate against it. A cluster call answers like a
   healthy cluster only when pinned to both values. Otherwise it fails as kubectl does when it
   checks the certificate against the dialled address.
2. `test-preflight-through-a-tunnel-reaches-the-runtime-and-node-checks`:
   1. A context that dials `https://127.0.0.1:9443` and names `sandbox.example.invalid`: preflight
      passes, and the readiness, RuntimeClass and node checks each run pinned to both values.
   2. A context with no separate hostname: preflight passes, and each check runs pinned to the
      server alone.

## Testing Plan

1. `provider-test` and `cluster-test`: 31 tests, 175 assertions, 0 failures.
2. Mutation check: with the provider changed to drop the TLS hostname from its pin, the tunneled
   case fails both its assertions and the no-hostname case still passes. The existing
   `test-every-call-of-an-operation-reaches-one-api-server` fails too.
3. clj-kondo is clean on the changed file.

## Deployment Plan

None: test only.

## Related Issues/PRs

1. Closes #2637.
2. PR #2708 (merged): the fix this test covers.

## Checklist

- [x] Test covers the tunneled and no-hostname contexts
- [x] Mutation check run
- [ ] Copilot review addressed
