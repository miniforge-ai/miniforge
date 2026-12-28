<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Record the outcome of standalone acquisition

## Overview

Advance a provisioning operation to seeding or record a definite failure before allocation.

## Motivation

A provider response can disappear after allocation. The service must reconcile the effect
before announcing the target or reporting failure. Losing the journal acknowledgment
must not duplicate the observation.

## Changes in Detail

This API surface class 1 call requires a trusted, confirmed outcome under the transition fence.
Check the original request, allowing decision, attempt, prior transition and clock.
The fourth observation advances the operation to revision three.
Record the target and first lease generation on acquisition only.
An exact retry confirms the same write and preserves its time.

## Testing Plan

Use the signed journal. Test a denial followed by a transition, wrong operation,
attempt substitution, lease generation mismatch, store outage and conflicting retries.
Run focused tests, Polylith and the stable suite.

## Deployment Plan

Use only the confirmed result of the protected effect store.
Reconcile uncertain launches independently. Fence further work after any recording failure.
Keep execution and preview disabled until separately authorized.
Preserve the journal across rollback.

## Related Issues/PRs

- [Standalone service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Create progress](https://github.com/miniforge-ai/miniforge/pull/3556)
- [Provision decision](https://github.com/miniforge-ai/miniforge/pull/3570)

## Checklist

- [x] Preserve the signed journal and event schema.
- [x] Keep provider credentials and internal resource identifiers private.
