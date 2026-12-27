<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Check the local orders application through its lease

## Overview

Add a trusted driver for the private orders application. Keep the driver
inside the opt-in Sandbox HTTP base. It starts no service.

## Motivation

The verifier needs a fresh join from the assigned application.
A stale revision, sibling response or partial reply cannot establish readiness.

## Changes in Detail

The API surface class 1 Clojure function accepts EDN and calls the
API surface class 2 JSON fixture through a trusted execution callback.
It sends a fixed command to the workspace. The credential travels on standard input.
The driver checks the complete response and returns only the expected fields.
It never retries. A lost reply can follow a committed mutation.

## Testing Plan

Check malformed input, cancellation, duplicate fields, changed revisions,
mismatched identity and unavailable transport. Exercise empty, static
and generated data through disposable application pairs. Verify a payment
in one copy leaves the other unchanged.

## Deployment Plan

Supply a protected per-environment credential. Bind the callback to the
current authorized lease and enforce the total deadline. Keep the application
private and reconcile an unknown result before any further write.
Withdraw the caller on rollback. This driver grants no access.

## Related Issues/PRs

- [Orders](https://github.com/miniforge-ai/miniforge/issues/3166)
- [Service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Application](https://github.com/miniforge-ai/miniforge/pull/3574)

## Checklist

- [x] Keep credentials out of command arguments and returned errors.
- [x] Test malformed and interrupted exchanges.
