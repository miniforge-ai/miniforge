<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(control-plane) Guard the first attested workflow launch

## Overview

Connect admission, first ownership and durable event publication in one class 1 controller operation.

## Motivation

The first workload transition requires a verified admission receipt and current authority.
A valid historical start cannot authorize another launch.

## Changes in Detail

Verify retained inputs against the newly admitted identity. Acquire the first attempt.
Publish a sequence-zero start for that owner and retain the receipt under the launch guard.
Recheck live authority before handing off the private snapshots.

## Testing Plan

Use local qualification fixtures and native run authority. Reopen the journal, retry a UUID,
corrupt a retained input, lose the receipt acknowledgment and stop before handoff.

## Deployment Plan

Only a qualified controller may supply host ports and the shared stop flag.
No production key store, workload adapter or provider is enabled here.
Reconcile uncertain outcomes before any further work.

## Related Issues/PRs

Based on main. Depends on #3094, #3096, #3097 and #3184 under #2859.

## Checklist

- [x] Keep the authority root and signing capabilities inside the controller.
- [x] Refuse missing or conflicting admission records before dispatch.
