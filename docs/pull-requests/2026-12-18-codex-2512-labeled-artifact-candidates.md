<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(artifact): retain labeled candidates outside compute

## Overview

Add an internal artifact candidate boundary over immutable publication storage.

## Motivation

Hosted work needs a retained candidate whose identity, owner and restrictions
cannot be supplied by the worker. The current publication API is a storage
primitive and cannot establish these properties on its own.

## Changes in Detail

- Use trusted runtime scope and released input labels to publish a candidate.
- Bind candidate inspection to the current scope, label allowance and retention.
- Exercise the boundary against synthetic payloads and local publication storage.
- Use the existing canonical EDN printer for publication identity ordering so
  candidate verification remains stable under caller printer bindings.

Layer: application (API surface class 1, trusted in-process EDN). Base: `main`.
Depends on the existing immutable publication port (#3027).

## Testing Plan

Run `clojure -M:poly test brick:artifact` and the normal pre-commit checks.
CI runs the repository checks. The synthetic tests establish component behavior
only. Current permission is supplied by the trusted caller on each inspection.
The caller must bind the complete released input history and authorize the
exact candidate. The storage adapter must remain under host control.

## Deployment Plan

The new internal API can be composed with hosted authority and acceptance in
follow-up work. No storage migration is needed for existing artifacts.
Physical retention cleanup, accepted-artifact receipts, signed links, log
streams and provider exports require additional implementation.

## Related Issues/PRs

- Part of #2512 (artifact policy and access).
- Related to #2508 (artifact evidence references) and #3068 (hosted context labels).

## Checklist

- [ ] Candidate publication and inspection tests pass.
- [ ] Pre-commit and CI pass.
- [ ] Current-head review findings are resolved.
