<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Bind polling replies to the requested operation

## Overview

Read an authorized mutation reference, operation snapshot or expired replay cursor from the local v1 service.

## Motivation

The first-party caller needs the same operation after an uncertain reply. A different operation,
an arbitrary URL or a malformed snapshot could divert recovery or expose the wrong result.

## Changes in Detail

API surface class 2 uses the N5 Sandbox response fields. Require a canonical operation UUID and its
exact polling or replay path. Require a matching ID, bounded watermark, cursor, revision, cancellation
indicator and complete display fields for a local snapshot. Use the existing projection and UTC checks.

## Testing Plan

Check accepted work, recorded failure, recovery before allocation, lost history, wrong IDs, unauthorized
responses, duplicate fields and redirects. Run the existing service and decoder tests, Polylith and the
full test plan.

## Deployment Plan

Only the opt-in lifecycle library changes. Enable the local reader with a compatible service.
A transport must authenticate the target, negotiate the version, limit bytes, forbid redirects and
require fresh responses. Rebuild paths from typed IDs. Never follow a URL supplied by a response.
A refused decode cannot establish failure or justify a new allocation. Retry with the original key.
No stored representation changes. Roll back together with callers.

## Related Issues/PRs

- [Service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Operation replay](../../specs/normative/N5-delta-sandbox.md#operation-replay)
- [Control availability](https://github.com/miniforge-ai/miniforge/pull/3512)

## Checklist

- [x] Keep the operation distinct from the allocated environment.
- [x] Leave delivery, authorization and outcome checks to their owners.
