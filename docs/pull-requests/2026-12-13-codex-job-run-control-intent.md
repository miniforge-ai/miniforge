<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-run): retain private control intent in history

## Overview

Part of #2508. The run model can retain a queued control's request,
authenticated actor IDs and authorizer policy revision.

## Motivation

A reconciler must recover the exact intent from durable history before it
tries an effect, including the job revision and any candidate binding.

## Changes in Detail

- Bind newly recorded intents to the queued control, job revision, and any
  candidate hash and policy revision they name. Old histories still replay.
- Chain the intent into the internal history hash. Omit its private fields
  from the public event and job projections.

## Testing Plan

Run the job-run brick tests. Verify retention, wire projections, effect state
independence and refusal of stale or mismatched bindings.

## Deployment Plan

The trusted service supplies intent after authorization. A control
reconciler must verify effect evidence and current authority before advancing
the control.
