<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Preserve identity while provisioning is uncertain

## Overview

Keep confirmed creation IDs on a pending claim for independent recovery.
API surface class 1.

## Motivation

If a final observation fails after creation, the next controller needs
the original namespace and workload IDs to verify the placement.

## Changes in Detail

A provider may request reconciliation. Record uncertainty and retain the
original IDs under the claim without issuing a lease. Pass them to the
authorized observer. Require matching namespace and generation before
adoption. A replacement remains pending. The controller never infers a
workload ID from a later read.

## Testing Plan

Exercise both kinds of reservation, a replacement, claim loss, a failed
ledger write, a lost reply and authorized adoption after restart.

## Deployment Plan

Upgrade controllers before enabling guarded providers. Drain and reconcile
outstanding claims before downgrading. An older controller cannot interpret
the pending identity. A missing create receipt still requires separate
inspection.

## Related Issues/PRs

- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Guarded acquisition](https://github.com/miniforge-ai/miniforge/pull/3827)

## Checklist

- [x] Keep the provider opt-in.
- [x] Keep the claim distinct from the active environment.
- [x] Preserve unsuccessful observations for retry.
