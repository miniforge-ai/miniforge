<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: Read unresolved OPSV rollback evidence

## Overview

Add the unresolved rollback disposition required by N7 and N8 to the
N6 evidence contract and reader.

## Layer and dependencies

Evidence contract and canonical schema. Base: `main`. No open dependencies.

## Motivation

Full stop can forbid a required rollback. A dispatched rollback can also
have an unknown outcome. Neither case proves success or a confirmed failure.

## Changes in Detail

Accept `:unresolved` when the evidence references a disposition artifact.
Preserve every existing rollback status. No producer changes in this PR.

## Testing Plan

Round-trip sealed evidence with unresolved rollback. Verify the status is
preserved and missing artifact references are refused. Cover older statuses.

## Deployment Plan

Roll out reader support before enabling producers of the new status. Older
validators reject it. No workload writes or new authority are added.

## Related Issues/PRs

N7 §7.3, N8 §3.4.2 and §3.5, and N6 §2.8.

## Checklist

- [x] Verify legacy and unresolved evidence in Babashka.
- [ ] Complete current-head CI and review.
