<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent-environment): withdraw a namespace key when its grant is revoked

## Overview

A provider that offers namespace keys must be able to withdraw access from an existing
environment. A refused operation cannot assume that the caller stopped using the key.

## Layer

Controller and provider contract. Based on main after #2838.

## Motivation

A grant can be revoked while a tool is running. Refusing the next exec alone leaves
that tool able to deploy with the existing key.

## Changes in Detail

The controller checks the live provision grant before a leased operation and between
readiness attempts. It uses the recorded target for revocation.
A refused call records a separate withdrawal step, applied or uncertain, including
when the judge rechecks the grant between attempts. The refusal sink runs on a
protected thread so an interrupt during withdrawal cannot close its file channel.
An unavailable lookup refuses work without destroying the binding. Release remains available.

## Testing Plan

Exercise keyed and ordinary leases with the fake provider, including failed revocation.
A keyed outage test checks that work stops, the binding remains and release succeeds.

## Deployment Plan

Deploy before enabling Kubernetes issuance. Existing unkeyed providers require no changes.

## Related Issues/PRs

Part of #2511 after #2838. The separate Kubernetes policy change is #2856.

## Checklist

- [x] Verify revocation and rechecks, including namespace recreation before and after withdrawal.
- [x] Run the affected project tests.
