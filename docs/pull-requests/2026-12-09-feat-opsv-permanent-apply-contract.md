<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: Specify separate authority for permanent OPSV apply

## Overview

Define the operator-approved permanent-apply effect class in N10 and have N7
reference it. Temporary trial, load, and PR grants do not authorize it.

## Layer and dependencies

Normative authority contract. Base branch: `main`. No open prerequisite PRs.

## Motivation

N7 calls for governed permanent apply, but N10 names only the temporary staging
scope. A distinct class prevents temporary authority from being mistaken for
permission to change the deployed policy.

## Changes in Detail

N10 binds apply to the verified proposal, exact target and payload, and the
original target's verified rollback plan. Rollback needs a fresh, separate
grant for its exact operation. The contract does not broaden N8 exceptions.

## Testing Plan

Check N7, N8, N10, and the work item for consistent prerequisites and outcomes.
Check that verify-before-apply does not depend on evidence finalized after apply.
The contract lists negative tests for cross-class grants and stale bindings.

## Deployment Plan

Specification only. No provider calls, runtime changes, or new live authority.

## Related Issues/PRs

`work/n07-opsv-governed-actuation.spec.edn`; N7 §5.4 and §7.3.

## Approval Record

On 2026-12-09, the operator selected “Use a distinct permanent-apply class
(recommended)” in the N7 implementation session.
The approval covered a separate `:effect/policy-apply` class with exact
verified candidate, target, payload, and rollback bindings.
The operator approved specification and implementation only, not live apply.
Full stop still forbids rollback under the stopped run.

## Checklist

- [x] Verify the authority, rollback, and evidence ordering by cross-reference.
- [ ] Complete current-head CI and review.
