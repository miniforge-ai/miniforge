<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Recheck the orders plan before dispatch

## Overview

Build the workspace request for an approved standalone orders operation.
Keep this API surface class 1 function inside the opt-in Sandbox data component.

## Motivation

A retry may arrive after the installation changes. Starting a new lifetime on
each retry could keep an expired environment alive. Giving the workspace the
entire budget would leave no room for the database and API.

## Changes in Detail

Compare the confirmed admission with the protected approval. Resolve the
plan again using current target observations and check the approved digest
and policy revision. Carry the original tenant, run and task into the request.

Use the earlier of the approval expiry and the original admission time plus
the plan lifetime. Assign the workspace only the resources left after both
services. A mismatch or expired request returns nil.

## Testing Plan

Change each admission identifier, image and policy revision. Lose isolation
evidence. Check both expiry boundaries and the exact workspace budget.
Validate the resulting request against the agent environment contract.

## Deployment Plan

The service must authenticate the approval and bind the current caller,
target and policy under its authority lock. Recheck them at handoff.
The issuer still controls provision. This function starts no service.
On rollback, withhold dispatch and preserve the original admission.

## Related Issues/PRs

- [Service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Orders placement](https://github.com/miniforge-ai/miniforge/pull/3573)

## Checklist

- [x] Keep the original deadline across retries.
- [x] Preserve the approved resource budget.
