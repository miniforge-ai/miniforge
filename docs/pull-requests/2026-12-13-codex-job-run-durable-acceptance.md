<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-run): record receipt-bound acceptance decisions

## Overview

Part of #2508. Apply an application decision and its receipt in one job event.

## Motivation

An authorized request to accept a candidate is a durable intent. The
application's confirmed decision and its observation are separate facts.

## Changes in Detail

- Bind a private receipt reference to the exact run, control ID, candidate,
  decision and policy revision.
- Project the domain decision only when the application receipt and the
  applied control enter the same committed event.
- Require the same receipt reference on a separate verification event.
- Keep the resource bindings private and preserve replay of older event history.

## Testing Plan

Run the job-run brick tests. Check both decisions, separate verification,
legacy replay, copied receipts and stale bindings.

## Deployment Plan

The state model expects a trusted application adapter to produce and verify
correlated receipts. The service does not derive these records from worker
output.
