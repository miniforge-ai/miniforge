<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Verify a fresh orders application read

## Overview

After seeding or resetting an orders environment, compare an independent
application read with the approved baseline while the writer fence is held.

## Motivation

A successful seed tells the controller that a write completed. A reader
can still be serving a different clone, an old revision or the wrong join.
Two clones of the same scenario have identical logical fingerprints.

## Changes in Detail

- Reconstruct the pinned data recipe. Confirm the stored scope, exact rows
  and expected revision before invoking the application reader.
- Pass one fresh UUID challenge. Require the trusted reader to report
  the same challenge, tenant, environment, revision and complete joined
  unpaid orders. Reject extra fields and stale or partial responses.
- Confirm the same baseline and revision again. Return the revision and
  fingerprint only. Withhold readiness when a read fails or a write races it.

## Testing Plan

Run the empty, static and synthetic recipes. Swap responses between
environments. Replay an earlier response, change the customer or due date,
return a private error and race the read with payment and reset. Confirm
that even a reset to identical content invalidates the prior revision.

Exercise a separate read-only SQLite query over synthetic rows and compare
its results with the component. Run focused tests, lint, Polylith and the
stable-derived plan.

## Deployment Plan

The trusted service must authorize access and pin the physical store before
calling `verify-orders!`. Bind the reader to the actual authenticated
application and lease. Enforce the approved deadline, keep writers fenced
and verify current authority through the readiness decision. A challenge
only detects a stale reply. It cannot authenticate the endpoint.

This check qualifies data only. Keep preview and execution fenced until
every independent provider and application check passes. To roll back,
withhold readiness and preserve the dataset for reconciliation.

## Related Issues/PRs

- [Orders definitions and data](https://github.com/miniforge-ai/miniforge/issues/3166)
- [Orders storage](https://github.com/miniforge-ai/miniforge/pull/3463)
- [Lifecycle contract](../../specs/normative/N16-sandbox.md#5-data-and-lifecycle)

## Checklist

- [x] Confirm original rows and revision on both sides of the read.
- [x] Cover changed data, replay and a foreign environment.
- [x] Leave service integration and real provider qualification open.
