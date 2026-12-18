<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(core): reserve and retain workflow identities

## Overview

The trusted controller reserves a workflow UUID and retains its signed admission record.

## Motivation

Retrying an interrupted request must never issue a second identity for the same run.

## Changes in Detail

- Require a durable ledger and independent host qualification before issuing an identity.
- Reserve each UUID before signing. Keep the reservation if issuance fails.
- Read back and verify the exact published record. Reject rewrites and foreign roots.

## Testing Plan

Race initial registration, reopen the ledger and check missing keys, rewrites and interrupted issuance.

## Deployment Plan

The host must isolate custody and storage from same-user workloads and prevent rollback.
The file ledger demonstrates restart behavior only. This change does not qualify a deployment.
Execution-grant retains exclusive control of live ownership and stop decisions.

## Related Issues/PRs

Builds on #3077 and complements the full-stop contract in #3079.

## Checklist

- [x] Keep authority outside checkpoint storage.
- [x] Fail closed on an uncertain publication.
