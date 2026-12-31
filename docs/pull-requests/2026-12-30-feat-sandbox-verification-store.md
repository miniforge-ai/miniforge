<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Confirm the original orders verification record

## Overview

Retain a signed verification record for one admitted operation.
Recheck its exact statement and independent evidence before reuse.

## Motivation

After a lost response the local service needs the same evidence
reference. An entry copied to another ledger must fail even if the
installation uses the same signing key.

## Changes in Detail

Sign the acknowledged store identity and generation, operation key,
first revision and verified statement. Confirm the retained row before
returning it. On recovery, check the private evidence reference against
fresh independent observations and confirm the row again.

## Testing Plan

Copy a signed row to another ledger. Substitute a different grant,
verifier, signing key or evidence reference. Replace the original
entry at a later revision. Exercise a missing observation, recovery
without permission to create and a repeated call after a lost reply.

## Deployment Plan

Keep the ledger and signing custody private. Under the service lock,
supply a verified baseline read, current admission and a trusted
independent verifier. It must bind the statement to one stable
reference and recheck the actual workload on every request.
Permit creation only before publishing the first observation.
Treat missing or uncertain results as unverified. Retain the original
ledger, independent evidence and signing custody during rollback.
This change does not publish readiness or grant execution.

## Related Issues/PRs

- [Definition and data](https://github.com/miniforge-ai/miniforge/issues/3166)
- [Local lifecycle](https://github.com/miniforge-ai/miniforge/issues/3167)

## Checklist

- [x] Bind the signature to the acknowledged store.
- [x] Reject changed or missing evidence.
- [x] Exercise recovery and substitution.
