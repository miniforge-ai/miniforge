<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(control-plane) Verify the selected runtime at task acquisition and submission

## Overview

Check the signed runtime allowance and live native owner before acquiring an environment and before
starting work inside it.

## Motivation

A provider may disappear or a different attempt may take over while acquisition is in flight.
A selection made before acquisition cannot authorize an agent to start.

## Changes in Detail

Reserve the exact selection for a task before asking its executor to acquire an environment.
Keep provider waits outside launch exclusion. Record selection failure in the protected evidence path.
Reload the task, match the acquired receipt and retain independent provider observations.
Check again after retention before handing off to the host that enforces the grant.

## Testing Plan

Exercise native ownership with local controller ports. Test provider loss, task and class substitution,
policy withdrawal during reservation, authority transfer, missing acknowledgments and replay.

## Deployment Plan

Keep unqualified deployments closed. Use only with protected custody, exact provider identity checks,
current grants and independent containment authority. The test adapter cannot qualify a live provider.

## Related Issues/PRs

Covers the controller handoffs in N11 sections 7 and 10 under #2859. Uses #3218 and #3324.

## Checklist

- [x] Exclude worktree fallback on governed tasks.
- [x] Recheck owner and authorization after acquisition.
- [x] Keep unconfirmed launches subject to reconciliation.
