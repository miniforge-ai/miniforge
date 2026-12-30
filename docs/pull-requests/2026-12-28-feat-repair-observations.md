<!-- Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0. -->
# feat(phase): derive bounded observations from repair outcomes

## Overview

Record typed outcome, source position, attempt, known digest and bounded rule sites. Exclude wholly unassessed errors
from repair instructions while retaining mixed denials. The denial still blocks.

## Motivation

The latest verification can replace an earlier result. A restart can also
erase the difference between a completed attempt and an unavailable check.

## Changes in Detail

API surface class 1 (internal domain boundary). The workflow and
implementer exchange EDN in process. No external reader is exposed.

Phase domain layer. Base main. Land after [#3681](https://github.com/miniforge-ai/miniforge/pull/3681).
Bind observations to the local origin, workflow, version, task, principal,
tenant and ordered path scope. Keep 32 rows. Check the current reader before
projecting up to three rows for implementation. Neither storage nor delivery
is enabled until the workflow and handoff changes land.
See [N2D.RM](../../specs/normative/N2-delta-repair-memory.md) for the contract.

## Testing Plan

Run repair-observation-test, repair-memory-test and unfinished-check-test. Verify skipped phases, mixed findings and
unavailable checks.

## Deployment Plan

Merge in order after signed commits, review and CI. Keep live recall
disabled by default. No new controller or blackboard access is enabled.

## Related Issues/PRs

[Denial history #3609](https://github.com/miniforge-ai/miniforge/pull/3609)
and [prompt budget #3395](https://github.com/miniforge-ai/miniforge/pull/3395).

## Checklist

- [x] Inspect the local diff and isolate other sessions' work.
- [ ] Rerun JVM tests at the PR head and verify hooks, standards review and signed commits.
- [ ] Resolve review threads and confirm CI on the final head.
