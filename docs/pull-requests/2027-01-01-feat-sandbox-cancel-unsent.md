<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Settle cancellation after a confirmed refusal

## Overview

The local worker can finish a cancelled create when the protected
acquisition record proves that no submission occurred. This internal
API surface class 1 change adds no command or route.

## Motivation

A cancellation can arrive after a refusal and before the worker
records the outcome. Waiting for a lease in this case leaves both
operations open indefinitely.

## Changes in Detail

Check the signed request, decision and any provisioning transition
against the original admission. Confirm the cancellation and event
order under the service fence. Reopen the signed create record before
finishing the cancellation. On restart use the original terminal time.
Record no environment or cleanup event. An acquired lease still requires
containment. An uncertain submission still needs independent evidence.

## Testing Plan

Cancel before dispatch, after a confirmed refusal and after launch.
Interrupt the worker between the decision and provisioning. Refuse
a different journal. Lose the cancellation result and recover later.
Confirm both outcomes without a new launch or duplicate event.

## Deployment Plan

Keep the local worker opt-in. Call recovery outside the service fence.
Only use a trusted adapter that distinguishes a definite refusal from
an uncertain result. Retain the admission, marker and journal until
both operations settle. For rollback stop dispatch and reconcile any
partial writes with the current worker before restoring its predecessor.

## Related Issues/PRs

- [Local lifecycle](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Orders worker](https://github.com/miniforge-ai/miniforge/pull/3803)

## Checklist

- [x] Require a confirmed refusal and signed history.
- [x] Test partial writes and replay.
- [x] Document deployment and rollback.
