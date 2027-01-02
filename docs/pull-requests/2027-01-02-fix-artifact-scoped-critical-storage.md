<!--
  Title: Miniforge.ai
  Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(artifact): preserve critical storage failures for an opted-in caller

## Overview

API surface class 1: internal Clojure effect boundary. No wire change.

## Motivation

An ordinary storage error means publication is unconfirmed. Converting
a nested interruption or fatal error to the same result prevents a
native caller from completing cancellation or settlement correctly.

## Changes in Detail

Confine the policy to the calling thread. Worker threads cannot
inherit it. Captured callbacks cannot restore it. Check the original
error before decoding structured data. A fatal error takes priority
over interruption, including an interrupted file channel. Release
temporary files once with the interrupt flag held off. Keep ordinary
anomaly results unchanged.

The native storage runner includes the existing effect transaction
fixtures. No suite, deadline or storage qualification check changes.

## Testing Plan

Exercise the storage protocol through publication and read. Test both
the ordinary and opted-in caller, including interruption, fatal causes,
scope exit, captured bindings and an interrupted file channel. Run
the existing directory and publication regressions. Check that a fatal
release outranks an interrupted write. Pass structured errors through
the confirmation port with and without the opt-in.

## Deployment Plan

No migration or runtime configuration. Callers retain the existing
policy until they explicitly opt in.

## Related Issues/PRs

Stacked on [fatal-first cleanup](https://github.com/miniforge-ai/miniforge/pull/3857).
Supports [N7 native settlement](https://github.com/miniforge-ai/miniforge/pull/3856).

## Checklist

- [ ] Run both runtimes and strict lint.
- [ ] Review against the pinned standards.
- [ ] Pass CI and both Copilot reviews.
