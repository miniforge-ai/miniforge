<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(core): reserve and retain workflow identities

## Overview

This class 1 API builds on main. The trusted controller reserves a workflow UUID and retains its signed admission record.

## Motivation

Retrying an interrupted request must never issue a second identity for the same run.

## Changes in Detail

- Require a durable ledger and independent host qualification before issuing an identity.
- Resolve the exact definition, specification, contract, intent, constraints and policy through trusted host functions.
- Default fresh requests to governed mode. Require explicit policy approval for local execution.
- Verify retained bytes before signing and return private copies on subsequent reads.
- Reserve each UUID before signing. Keep the reservation if issuance fails.
- Read back and verify the exact published record. Reject rewrites and foreign roots.

## Testing Plan

Reject unsupported values and malformed text before retaining bytes or reserving a UUID.
Require one-based contiguous revisions before the first write. Inject failed and lost publication acknowledgements,
unavailable reads and mismatched records. Reopen each store and verify that issuance stays closed.
Race initial registration, reopen the ledger and check missing keys, rewrites and interrupted issuance.

Change each retained input, deny policy and request invalid versions. Verify that none permits an admission or trusted read.

## Deployment Plan

The host must isolate custody and storage from same-user workloads and prevent rollback.
The controller supplies durable reads and conditional writes through its ledger port. Only the tests depend on
the optional ledger component. The file ledger demonstrates restart behavior only.
This change does not qualify a deployment.
Execution-grant retains exclusive control of live ownership and stop decisions.

## Related Issues/PRs

Builds on #3077 and complements the full-stop contract in #3079.

## Checklist

- [x] Keep authority outside checkpoint storage.
- [x] Fail closed on an uncertain publication.
