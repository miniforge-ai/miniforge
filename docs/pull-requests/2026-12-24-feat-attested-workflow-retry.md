<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(control-plane) Reverify automatic retries against the committed workflow state

## Overview

Allow a qualified controller to restart a running, paused or blocked workflow under a new attempt.

## Motivation

A retry crosses a process boundary. Neither a correlation ID nor a machine snapshot identifies the
protected workflow that the child is authorized to resume.

## Changes in Detail

Store the signed mode and identity digest alongside the original owner, checkpoint reference and next
event position. Require an exact protected plan for the authenticated actor and expected UUID.
Reconstruct the plan from live state and require an atomic match when consuming permission.
Reuse the normal continuation path
for transfer, receipt retention and guarded handoff. Only an acknowledged handoff returns the
confirmed successor and event coordinates.

## Testing Plan

Exercise a governed restart, a permitted local restart, stale plan fields, repeated delivery, terminal
and queued workflows, missing acknowledgment and a mismatched actor. Verify the returned coordinates
against the retained receipt.

## Deployment Plan

Use only with protected retry storage and a qualified continuation host. Keep execution clients out
of planning and verification. The host checks that the prior owner can be displaced and reconciles
uncertain operations before allowing continuation. Development launchers remain separate.

## Related Issues/PRs

Extends #3324 for N2 §8, N2 checkpoint delta §4 and N5 §2 under #2859.

## Checklist

- [x] Require the signed mode in the plan.
- [x] Authenticate history again in the child.
- [x] Keep terminal retries out of same-run continuation.
