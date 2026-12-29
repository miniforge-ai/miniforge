<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(effect-transaction) Check live workflow authority when submitting an effect

## Overview

Limit the local controller to the exact signed operation granted to the current workflow attempt.

## Motivation

An authenticated proposal can outlive its owner. General commit paths lack run exclusion.
A grant that covers only part of the proposed scope may authorize multiple operations.

## Changes in Detail

Reserve workflow proposals at durable read, including those with only one owner field or with the
complete action, target and payload but no owner. The workflow entry requires all four owner fields
and a specific action, target and payload. Use the existing signed proposal, independently pinned grant ID and guarded
claim. Require an exact nondelegable root grant.
Pin the runtime custody to the qualified adapter retained by the controller. Check current ownership
under launch exclusion, verify admission and policy at claim, and check again
before submitting. Confirm the durable issuance under the revocation lock at both points. Leave uncertain submissions
for reconciliation.

## Testing Plan

Exercise the generic commit paths with partial workflow proposals. Use a locally qualified controller,
a real attempt change and signed grants. Verify that scope substitution, an old owner, unavailable
custody, revoked issuance or policy withdrawal cannot cause submission. Check the opt-in project boundary.

Interrupt a caller during a claimed submission. Confirm the controller keeps its storage exclusion
through settlement, preserves interruption and reports uncertainty without repeating the effect.

## Deployment Plan

Keep the workflow entry private to the trusted host. Require independent qualification of the effect
store, policy, revocation, grant store and signing custody. Only synchronous submission of a text
payload is covered here. The host must preserve the exact target and payload, enforce the action
and observe any asynchronous completion outside run exclusion.

## Related Issues/PRs

Implements the transaction checks in N10 §1.1 under #2859, using the run guard from #3094 and
the controller admission established by #3096 and #3191.

## Checklist

- [x] Keep proposal routing independent of caller overrides.
- [x] Preserve existing guarded claims and durable outcomes.
- [x] Leave unqualified deployments closed.
