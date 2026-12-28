<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(worker-model): fence successor reservation for hosted cancellation

## Overview

Resolve the exact supervised root job attempt and its acknowledged successor
links. Retain a cancellation marker for its current attached leaf under the
same placement lock used to reserve a successor.

## Motivation

A cancellation that only reads the current successor can race a later successor
reservation. A root job attempt also differs from the worker attempt of its
replacement placement.

## Changes in detail

- Add a nested worker-model cancellation-fence interface that resolves and
  retains the root scope, root job attempt, winning control ID, intent hash,
  exact leaf ID, worker attempt and attachment digest. Read confirms matching
  evidence and distinguishes newly admitted stops from replay.
- Claim an active leaf's cancelled placement outcome and exact control marker in one durable row
  under the same lock as terminal outcome publication.
  A completed placement cannot be newly fenced; an already failed and deleted source with an accepted
  checkpoint can be fenced against continuation.
- Refuse reservations after a leaf fence, including unresolved fence publication. A durable cancelled
  outcome also permits recovery of an interrupted marker publication.
- Follow acknowledged successor links only. Traversal is bounded to 256 placements;
  an unattached, unconfirmed or deeper chain remains unresolved.

## Testing plan

Synthetic durable authority tests exercise competing reservation while the stop
marker is being published, exact successor selection, wrong tenant refusal,
refusal before attachment, and retained evidence after settlement. Interrupt
marker publication and confirm that reservation remains fenced while the exact
marker is recovered. A stale callback attachment is rejected before outcome admission.
A fresh proof lookup returns nil until admission. A direct root cancellation test retains the winning control
and proves another control cannot claim its receipt or replay the native stop.

## Deployment plan

The single-root cancellation adapter opts into exact outcome admission and
native-stop deduplication. The fence is also the prerequisite to successor-aware
cancellation. Keep checkpoint continuation disabled in service composition until
the successor-aware adapter and composition land.

## Related issues and PRs

- Refs #2515.
- Depends on #3123 (checkpoint successor placement).
- Base: #3123 while developing, main before merge.
- Live native/EKS fault, acquisition and broader resource qualification remain open.

## Checklist

- [x] Focused synthetic tests pass.
- [x] Adversarial and rules reviews complete.
- [x] Normal pre-commit checks pass.
