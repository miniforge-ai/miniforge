<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(phase-opsv): hand off native inert-load creation

## Overview

Use the one-shot provider handoff for the native creation of an inert
load Pod. This is an API surface class 1 (internal EDN) change.

## Motivation

The admission callback should cover submission, not the potentially
slow response read. While observing the result, the supervisor still
needs to know that the owned effect has not settled.

## Changes in detail

Keep the existing exact authorization and POST body, and require the
same HTTP 201 receipt with the Pod UID and preserved scheduling gate.
Count the full durable transaction through final audit. Distinguish
known non-submission from uncertainty after launch without retrying.
Recheck the exact stored grant, its expiry and both stop fences after
HTTP preparation. The host supplies the opaque control handle, never
the serialized request. Loss of authority here sends no POST.

## Testing plan

Use mocked transports on Babashka and Java 21 to check the order of
admission release and observation, accounting across stop, exact
creation, refusals, and ambiguous results.

## Deployment plan

Base: `feat/opsv-native-replica-handoff` until #3065 merges. Retarget
to `main` with a clean child-only diff and re-run the gates before merge.
Nothing here releases a scheduling gate, enables a live experiment,
or claims durable full-stop or restart support.

## Related issues and PRs

- Depends on [#3065: replica handoff and accounting](https://github.com/miniforge-ai/miniforge/pull/3065)

## Checklist

- [ ] Verify both runtimes and normal local gates.
- [ ] Pass hosted CI and both reviews on the final target.
