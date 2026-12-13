<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: Project OPSV policy candidates from sealed evidence

## Overview

Provide the evidence read model for one OPSV run in the N5 Fleet drill-down.
This slice covers candidate status, not the Fleet screen or a deployed-policy observer.

## Layer

Read-only application projection in the evidence-bundle component.
API surface class 1: in-process EDN.
Base branch: `main`. No open prerequisite PRs.

## Motivation

N5 requires the policy view to distinguish proposed, verified, and current policy.
An N6 record contains proposal identities and run-level verification.
Neither verification nor a provider reference proves what is deployed now.

## Changes in Detail

The evidence interface validates the existing publication seal before projection.
Candidate rows preserve the canonical hash and artifact link.
A run verdict labels its sole candidate verified or failed.
With several candidates, the run verdict cannot identify one, so each stays proposed.
The current policy remains unknown until a separate observation establishes it.

The interface points inward to the pure projection and existing seal validator.
No separate mutable status store or new brick dependency is needed.

## Testing Plan

Use the N6 seal producer to create inputs, then round-trip the canonical EDN.
Test passing and failing verification, ambiguous attribution, and invalid evidence.
Check that apply references cannot masquerade as current policy.
Exercise the adapter against the artifact reopened after the simulated seven-phase run.

## Deployment Plan

No deployment, provider calls, or changes to authority.

## Related Issues/PRs

Partial implementation of `work/n07-opsv-cli-tui-drift.spec.edn`, N5 §3.2.6 and N6 §2.8.

## Checklist

- [ ] Verify candidate provenance and projections.
- [ ] Complete current-head CI and review.
