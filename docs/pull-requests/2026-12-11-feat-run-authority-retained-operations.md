<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(execution-grant): bind durable run authority to retained storage

## Overview

Use the storage worker for every run-authority record operation. A live
qualification handle, not a pathname, identifies the authority store.

## Motivation

Reopening a qualified pathname can reach a different directory. N8 full stop
requires durable, monotonic run state; a replacement directory cannot stand
in for the qualified store.

## Changes in Detail

Foundation layer. The internal EDN interface (API surface class 1) validates
run identities and stop requests. File durability consumes the handle,
enforces the byte and process bounds, and serializes operations per run.
Execution grant owns decoding, stored identity, and transitions.
Registration reserves once and never fills an already reserved hole. Stop
compares the last observed checksum, or explicit absence, and preserves the
first acknowledged stop. A conflict or uncertain write is not success.
Individual grant storage and records are unchanged.

## Testing Plan

Check malformed, substituted, missing and reserved inputs; compare-and-write
conflicts; lost acknowledgment; cross-process contention; and late
registration. Run the focused suite on both Java 21 products, source
Babashka, and a fresh CLI package. Run the native-storage matrix, lint,
Polylith, and size gates on the exact head.

## Deployment Plan

Base branch: `main`, after the qualified record adapter merges. No live
infrastructure action or new grant authority. Hosts still need a separate
change to wire authorization, dispatch, containment, and checkpoint restart.

## Related Issues/PRs

- [#2530: original run-state foundation](https://github.com/miniforge-ai/miniforge/pull/2530)
- [#2768: retained record worker](https://github.com/miniforge-ai/miniforge/pull/2768)
- [N8 §3.5: Full Stop](../../specs/normative/N8-observability-control-interface.md#35-full-stop)

## Checklist

- [ ] Exact-head native runtime matrix and standards pass.
- [ ] CI and both Copilot reviews are green and all threads resolved.
