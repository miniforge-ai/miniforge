<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor: lossless durable authority encoding

## Overview

Extract the pure encoding layer needed by #2530's durable run fence.
Printer settings and invalid UTF-16 must not corrupt authority records.

## Layer and dependencies

Pure serialization foundation, branched from main after #2567.
No storage qualification dependency or new component-interface API.
The codec vars are namespace-public for execution-grant sibling consumers only.
Other components must continue to use execution-grant.interface, not store-codec.
The concrete next consumer is #2530's run-publication boundary.
Its real-handle integration tests remain in that PR.

## Motivation

The run-fence change exceeds the ordinary review budget after correcting test
placement and replacing fabricated root tokens with qualified handles.
This shared codec is independently testable and can merge first.

## Changes in detail

Deduplicate timestamp conversion while preserving missing and nil fields.
Recognize the run authority timestamps alongside existing grant timestamps.
Supply printer-independent EDN and strict UTF-8 encoding for the run publisher.
Reject malformed surrogate sequences instead of silently replacing their data.
Do not change stored grant schemas, publication policy, or execution authority.

## Testing plan

Use real issued grants and producer-shaped active/stopped records.
Check EDN replay, Date normalization, missing/nil fields, hostile printer
bindings, valid Unicode, and malformed surrogate refusal.
Run affected project compositions and stock/packaged Babashka serially.

Five codec tests / 16 assertions pass in Core, Miniforge, source Babashka,
and a fresh packaged CLI. Existing SQL temporal regressions pass two tests /
nine assertions in each JVM product. That suite requires java.sql.Time,
which stock Babashka does not expose.
Three fault controls produce four, one, and two expected failures, with zero
test errors in each of the four contexts. Two exact namespace examples pass in each.

## Deployment plan

No new dependencies, configuration, infrastructure actions, or authority grants.
The kernel consumer remains a separate PR with its own complete merge gates.

## Related issues/PRs

Consumer #2530; independent of #2555's storage qualification review.

## Checklist

- [x] Cross-runtime codec tests and examples.
- [x] Actual post-hook owner standards and adversarial review.
- [ ] Signed bounded commits; current-head CI, automatic and full review.
