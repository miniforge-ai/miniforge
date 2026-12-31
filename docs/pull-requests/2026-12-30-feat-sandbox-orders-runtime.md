<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Prepare a local orders provider for one admission

## Overview

Pair the Kubernetes provider with a resolver that checks the original
approval, plan, target settings and credential before every handoff.

## Motivation

A reviewed plan can become stale while the worker waits. A replacement
credential, changed target or withdrawn approval must stop dispatch.

## Changes in Detail

The opt-in Sandbox project includes the Kubernetes provider and orders
data components. Operator settings must name the context and absolute
paths to kubectl and its configuration. Reject service overrides, worker
egress and room access. Build the two services from the pinned plan.
Give each service the verifier for this allocation. Keep the proof in
the private file. Match capabilities against the observed target profile
and recheck the original expiry under the service lock.

## Testing Plan

Exercise a signed installation and real file custody with a local
provider constructor. Withdraw approval, vary identity, permissions
and provider settings, release the lock, expire the plan and remove
the credential. These tests make no cluster calls.

## Deployment Plan

Only use the pair with the matching worker and service lock. Protect the
executable, configuration, context and installation paths. Authenticate
the approval, settings and verified target on every lookup. Require a
separate preflight and launch decision. To roll back, drain workers,
retain the protected installation and reconcile any outstanding leases.

## Related Issues/PRs

- [Local lifecycle](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Credential installation](https://github.com/miniforge-ai/miniforge/pull/3756)

## Checklist

- [x] Keep default project dependencies unchanged.
- [x] Give the fixture only its verifier.
- [x] Cover refusal before dispatch and on recheck.
