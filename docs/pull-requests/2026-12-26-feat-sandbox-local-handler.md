<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Handle a bounded local request

## Overview

Connect the enrolled operator reader to a trusted operation service for the opt-in local API.

## Motivation

The listener must bound requests and withhold proof material from the service. The service must be able to
report an accepted operation or a recorded failure without exposing arbitrary paths or internal diagnostics.

## Changes in Detail

API surface class 2 uses the signed local request and N5 response shapes. Read one byte beyond the configured
limit to detect overflow. Forward a typed authenticated command at most once. Construct operation URLs locally.
Always prevent caching. Suppress diagnostics on refusals and transport failures.

## Testing Plan

Exercise private credentials, body overflow, modified requests, authorization refusals, lost acknowledgments,
malformed service replies, history expiry and version negotiation. Run Polylith, focused checks and the full suite.

## Deployment Plan

No listener starts. Supply a trusted local installation, immutable protected enrollment and a bounded operation
service. Enforce framing, header limits, timeouts and duplicate preservation at the transport. Hold the scope fence
through delivery. Recheck current access before revealing a resource, operation or error reference. Deliver only
redacted, authorized JSON projections. A failed delivery can follow acceptance. Recover with the original key.
Roll back with the local host. No stored data changes.

## Related Issues/PRs

- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Operator reader](https://github.com/miniforge-ai/miniforge/pull/3504)
- [Operations](../../specs/normative/N5-delta-sandbox.md)

## Checklist

- [x] Keep the service opt-in.
- [x] Keep browser sessions and remote serving separate.
