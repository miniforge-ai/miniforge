<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Check the resources applied to the local orders environment

## Overview

Compare the approved budget with independent observations of the workspace,
database and API. Keep these checks in the opt-in lifecycle component.

## Motivation

An accepted request can differ from what the provider runs. The controller
needs to detect a missing container, an unexpected allocation or an old reading
before allowing privileged use.

## Changes in Detail

The API surface class 1 predicate checks a normalized inventory. It requires
one distinct container per role and binds the entire inventory to the current
operation, tenant, target, lease, pod and challenge.

The requested and assigned resources must equal the approved share for each
role. The three shares must add up to the total. Compare measured CPU quota
and period by exact arithmetic and require the memory limit in bytes.
The storage check covers the assigned limit. Runtime disk enforcement
and isolation each need their own evidence.

## Testing Plan

Change the placement, reuse a container ID, omit a row and corrupt each
resource measurement. Check the same CPU ratio across different periods.
Exercise the resolved sample with a synthetic inventory.

## Deployment Plan

Use an independent observer and a fresh challenge. Match the live container
IDs across the pod status and runtime before calling the predicate. Preserve
the observation separately. Withhold readiness when the observer is missing
or the comparison fails. This check grants no authority.

## Related Issues/PRs

- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Orders placement](https://github.com/miniforge-ai/miniforge/pull/3573)

## Checklist

- [x] Reject missing, duplicate and unexpected observations.
- [x] Keep runtime details outside public operation replies.
