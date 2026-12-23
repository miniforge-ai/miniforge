<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-service): reconcile authorized pre-start cancellations

## Overview

Part of #2508. A trusted supervisor can apply and then verify a cancellation
while an admitted job still has no worker or acquired environment.

## Motivation

Pre-start cancellation can be decided using the durable run state and
current authority. Its verification should come from committed history.

## Changes in Detail

- Recheck the stored scope, current policy revision and target after loading
  the durable intent. Use the same write readiness gate as admission.
- Record a single revision-fenced application. A subsequent pass verifies the
  application from replayed history and acknowledges a separate verified state.

## Testing Plan

Run job-service tests. Verify refusal on revocation and scope mismatch,
one applied effect, a losing worker claim, and idempotent verified reads.

## Deployment Plan

Invoke this operation from a trusted supervisor. A running job needs a
separate worker and environment cancellation path.
