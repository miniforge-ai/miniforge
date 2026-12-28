<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(catalog): defer oversized repository trees without pausing discovery

## Overview

Let discovery continue with other repositories when a pinned GitHub tree exceeds the 8 MB limit.

## Motivation

[Run 49718179938](https://github.com/miniforge-ai/miniforge/actions/runs/49718179938) stopped at the
recursive tree for `stablyai/orca`. The collector treated the size limit as a host failure and paused
all source requests for a day. The published catalog stayed on its previous revision.

## Changes in detail

Defer the exact tree URL for 24 hours when curl reports a size failure on an HTTP 200 response.
Discard partial content, charge the batch for bytes written and skip the unavailable revision.
Keep rate limits, timeouts, other download failures and the batch budget under their existing controls.

## Testing plan

The offline tests cover the hosted curl exit 63, both observed curl 8.7.1 exit 56 diagnostics, stale partial
files, other revisions, expiry and failures that still require a pause. A live request for the failing tree
reached the 8 MB cap. The collector recorded the bytes once across two visits and prepared the next cached source.

## Deployment plan

The next refresh uses this change from `main`. There is no cache migration or change to the schedule.

## Related work

Follow-up to #3064 and #2604. Base branch is `main`.

## Checklist

- [x] Reproduce the original failure and verify the fix with the discovery suite and a live tree request.
- [ ] Confirm CI and review on the current commit.
