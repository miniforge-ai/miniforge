<!--
  Title: Miniforge.ai
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Observe exits after containment dispatch

## Overview

Report per-capsule Job and Pod exit observations separately from submission.

## Motivation

A submitted stop may have no effect. Confirming one capsule must not delay
dispatch to the rest of the run.

## Changes in detail

Finish all control submissions first. Recheck the authorized owner and
pinned capsule UUID on each protected host read. Return unconfirmed evidence
for a missing reader, an identity mismatch or an unavailable provider.
Preserve the original fence and dispatch observations.

## Testing plan

Exercise two capsules, a failed provider read, missing inventory, an audit
outage and cross-run and cross-reservation substitution on both runtimes.

## Deployment plan

No rollout. These observations do not verify credential quarantine or egress
isolation, establish complete run inventory or authorize recovery.

## Related PRs

Depends on the read-only Job exit reader.

## Checklist

- [x] Keep submission and provider evidence distinct.
- [ ] Verify both runtimes, hosted checks and both reviews.
