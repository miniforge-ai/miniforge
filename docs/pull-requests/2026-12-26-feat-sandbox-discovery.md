<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Check local discovery before use

## Overview

Validate the authenticated response from `GET /v1/capabilities` against the pinned local installation,
tenant and operator before selecting an operation.

## Motivation

An endpoint can change between invocations. A familiar display name cannot identify an installation
or a caller. An unsupported stream or isolation profile must stop the request before dispatch.

## Changes in Detail

The first local profile uses API surface class 2. The closed JSON object contains the following fields.

- `target` carries `mode` (local), `id` and `name`. The `operator` and `tenant` each carry `id` and `name`.
- `apiVersion` is 1.0. Select exactly 1.0 from `sandboxEventVersions` and use it on snapshots and streams.
- `operations` lists command names. `isolationProfiles` lists shared-kernel or dedicated-kernel.
  Require the requested operation and any required isolation. Empty lists advertise no support.

Use stable reference strings for IDs and redacted labels for names. Cap the transport before buffering,
require an authenticated, noncached response and derive pins independently. Treat support as a hint.
The service must still authorize each call and verify the actual isolation before privileged access.

## Testing Plan

Reject duplicate keys, excess nesting, stale scope, unknown fields and incompatible operations or profiles.
Exercise the existing discovery reader, mutation and event decoders. Run focused tests, Polylith and the
full test plan.

## Deployment Plan

Only the opt-in lifecycle library changes. No service is enabled. Roll back with its consumers.
Keep hosted profiles disabled.

## Related Issues/PRs

- [Standalone service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Discovery](../../specs/normative/N5-delta-sandbox.md)
- [Stream negotiation](../../specs/normative/N3-delta-sandbox.md)

## Checklist

- [x] Preserve the observation and request limits.
- [x] Keep authority and capability checks separate.
