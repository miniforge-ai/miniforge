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

Confine the exception policy to the calling thread. Worker threads do
not inherit permission to change failure handling. Pass original errors
to the cleanup component before decoding any structured failure. Prefer
a nested fatal error to interruption. Release temporary files once with
the interrupt flag held off. Keep ordinary anomaly results unchanged.

The native storage runner includes the existing effect transaction
fixtures. No suite, deadline or storage qualification check changes.

## Testing Plan

Exercise the storage protocol through publication and read. Test both
the ordinary and opted-in caller, including interruption, fatal causes,
scope exit and inherited bindings. Run the existing directory and
publication regressions.

## Deployment Plan

No migration or runtime configuration. Callers retain the existing
policy until they explicitly opt in.

## Related Issues/PRs

Stacked on [cycle-safe cleanup](https://github.com/miniforge-ai/miniforge/pull/3858).
Supports [N7 native settlement](https://github.com/miniforge-ai/miniforge/pull/3856).

## Checklist

- [ ] Run both runtimes and strict lint.
- [ ] Review against the pinned standards.
- [ ] Pass CI and both Copilot reviews.
