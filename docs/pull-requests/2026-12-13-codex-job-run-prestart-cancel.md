<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-run): apply pre-start cancellation atomically

## Overview

Part of #2508. Record the effect of an authorized cancellation while the run
is still admitted and has no acquired environment.

## Motivation

A revision-fenced cancellation can win against an execution claim without
interrupting a worker or requesting an external cleanup.

## Changes in Detail

- Move the control to applied and the execution to cancelled in one history
  event. Preserve a separate transition for verification.
- Require a queued cancel with retained intent and pre-start execution and
  environment states. Keep internal reconciliation fields out of wire events.

## Testing Plan

Run the job-run tests. Check the atomic transition, separate verification,
and refusal after execution or environment acquisition begins.

## Deployment Plan

A trusted reconciler supplies this event after rechecking current authority.
Controls that affect running jobs still need worker and environment evidence.
