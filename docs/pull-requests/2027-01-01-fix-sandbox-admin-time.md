<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(sandbox): preserve UTC precision in the admin portal

## Overview

Use the [N3 Sandbox time profile](../../specs/normative/N3-delta-sandbox.md)
for operation pages, observations and expiry. API surface class 1.

## Motivation

The lifecycle service accepts an event with more than nine fractional
digits. The portal rejected that snapshot and displayed an incompatible
service. Parsing a leap second as a Java instant could also shorten the
elapsed time shown on a completed operation.

## Changes in Detail

The lifecycle time interface derives decimal seconds from the existing
UTC validator and its leap dates. The portal retains the original strings
and rounds only for display. It treats less than one second remaining as
expired. Authority and deadlines remain with the service.
The opt-in agent-environments project that already includes the admin
component declares the lifecycle dependency for Polylith.

## Testing Plan

Run the portal and lifecycle tests, including a fractional leap second,
a subnanosecond stale boundary, invalid dates, a pending operation and a
terminal one. Check dependency isolation and the repository suite.

## Deployment Plan

Deploy the portal and lifecycle libraries together. No data migration or
wire change is needed. Roll back both libraries together. Earlier portal
versions may refuse high-precision observations.

## Related Issues/PRs

Part of [Sandbox administration](https://github.com/miniforge-ai/miniforge/issues/3168).

## Checklist

- [x] Keep the original timestamp on the operation page.
- [x] Exercise valid and invalid times at the portal boundary.
- [x] Reuse the existing UTC insertion table and parser.
