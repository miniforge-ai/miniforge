<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Resolve reproducible plans before allocation

## Overview

Resolve the fictional orders stack into a plan that an operator can review and approve.
The plan identifies logical inputs separately from any allocation.

## Motivation

A changed artifact, dataset, policy revision or isolation guarantee can invalidate an approval.
The service needs to detect those changes before it calls a provider.

## Changes in Detail

- Read one bounded EDN definition. Reject tags, duplicate keys, unsafe integers and unknown fields.
- Order services by dependency and break ties by declaration order. Check readiness deadlines and preview ports.
- Apply network defaults before computing the definition digest with the canonical v1 encoder.
- Match every catalog entry by kind, version and digest. Check static fixture bytes before returning a plan.
- Require verified isolation and compare resource requests with the environment provider's declared limits.
- Recompute the plan against current inputs on replay and refuse a missing or mismatched approval digest.

Only a trusted adapter supplies the catalog, policy and provider observations.
The resolver omits raw catalog content and descriptions. Admission must still check current authority and run live preflight.

## Testing Plan

Check the N16 sample against independent definition and plan digests.
Test invalid graphs, changed catalog bytes, seed and clock limits, static and empty profiles, and insufficient isolation.
Run the readiness checks and verify that the default products exclude this component.

## Deployment Plan

Only the opt-in environment project depends on the resolver.
This change performs no allocation, seeding or provider qualification.

## Related Issues/PRs

Part of [Sandbox definitions and data](https://github.com/miniforge-ai/miniforge/issues/3166)
under [N16 sections 4 and 5](../../specs/normative/N16-sandbox.md).

## Checklist

- [x] Keep catalog and provider authority outside the definition.
- [x] Leave application reads, clone separation and reset recovery for the data work.
