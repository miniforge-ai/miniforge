# docs: Define agent deployment and publication controls

## Overview

Bound execution, model routing and release by current authority. Separate rollout evidence from research results.

## Motivation

A signed attempt alone cannot show that a deployment is safe or that an external write is authorized.

## Changes in Detail

- N1–N6 define admission, policy stops, assessment scope, request correlation and sealed evidence.
- N8, N10 and N11 bind recovery, publication grants and isolation to the authorized run.
- N14 and N15 keep incomplete evidence from changing experimental status.
- Review clarified the evidence for isolated trials before the first assessment and the narrow
  audit-outage exception for fencing and demotion. Neither path authorizes live work.
- Upgrade failure readers before enabling v2 writers. Replay retains v1 records without requiring stop metadata.

## Testing Plan

Check mode omission, a late refusal, a revoked push and incomplete G0 against the linked sections.
Lint changed Markdown and verify the N-series references.

## Deployment Plan

Documentation only. Runtime changes and their regression tests ship separately.

## Related Issues/PRs

- Base branch is `main`.
- No prerequisite PRs.

## Checklist

- [x] Keep this change limited to contracts.
- [x] Include negative cases in the requirements.
