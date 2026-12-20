<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Bind a Kubernetes capsule to its workflow attempt

## Overview

A Job name is still the executor handle. The control plane now has a
separate signed identity for an exact Kubernetes capsule (N11 §4.4).

## Motivation

A replacement Pod or Job can reuse a name. Full stop must not use an
old record to target a new workload.

## Changes in detail

1. The host pins the cluster and namespace UIDs. Before acquisition it
   reserves a fresh capsule UUID with the task and a positive generation.
   This generation is separate from the workflow attempt fence.
2. Pass that reservation as `:capsule/reservation` to acquisition.
   After the Job and Pod checks, the executor retains only its UUID and
   generation alongside the native receipt. Options cannot replace UIDs.
3. The host uses the signed workflow, independently pinned attempt and
   protected reservation to issue a record from the fresh receipt and
   provider reads. Only governed workflows allowing Kubernetes qualify.
4. Recheck the signature, current reservation, physical cluster, namespace,
   Job, Pod and managing controller before every action. A resource version
   may advance; an immutable UID cannot change.

## Testing plan

Exercise legacy receipts, forged metadata, a different signer or workflow,
stale attempts and generations, ambiguous ownership and same-name replacement.
Run the capsule identity, full stop and Kubernetes admission tests and
require the normal public CI and both reviews.

## Deployment plan

No rollout or live mutation. This provides identity evidence only. The
trusted host must allocate generations monotonically, retain reservations
and signed records outside the workload, and read directly from the pinned
provider. Never issue from imported state. A later containment adapter must
still verify action authority, enforce UID preconditions at mutation and
confirm actual isolation and termination. No fallback to deletion by name.
Revert the new API and receipt fields together to roll back.

## Related PRs

Complements the full-stop controller and verified fencing in #3150.

## Checklist

- [x] Keep legacy executor handles and ownership checks
- [x] Use existing workflow signing and Kubernetes ownership contracts
- [x] Exclude workspace and credential fields from signed records
- [ ] Public CI and two independent current-head reviews
