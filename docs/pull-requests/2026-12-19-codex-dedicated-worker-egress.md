<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent-environment-kubernetes): verify hosted worker egress before launch

## Overview

Require a live, lease-bound NetworkPolicy for hosted dedicated-kernel placements.

## Motivation

A ready pod and a qualified cluster alone cannot show which destinations the current worker may reach.

## Changes in Detail

Create the policy before the pod. Check the complete namespace policy set at readiness and dispatch.
Carry the placement and original workload identity from the lease ledger.
Bind the policy UID to the pod and restrict admission to installed endpoint tuples.
The Kubernetes adapter implements the environment port. The worker continues to use that port through the lease controller.

## Testing Plan

Provider and governed worker tests cover provisioning, policy drift before and during launch, and an uncertain retry.
A local Kubernetes 1.32 API server accepted the policy and pod and rejected broader rules.
It had no nodes. Pod readiness timed out as expected and the test made no network enforcement claim.

## Deployment Plan

Reinstall provider access, configure exact gateway and DNS endpoints, and qualify the target before accepting work.
Drain older placements first. Suspend new launches during rollback.

## Related Issues/PRs

Base branch is main. No prerequisites. Related work includes #2510, #2509, #2734, #3013 and #3122.

## Checklist

- [x] Verify launch and refusal paths locally.
- [x] Document target enforcement responsibilities.
