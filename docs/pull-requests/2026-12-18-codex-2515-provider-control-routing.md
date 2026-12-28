<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-service): select provider control kinds and reconcile confirmed refusal

## Overview

The trusted job service can limit an installed provider-control pair to selected
control kinds. A cancellation adapter can also report confirmed absence of any
dispatch or admission, allowing a terminal queued cancellation to become refused.

## Motivation

Attaching a cancellation-only adapter must preserve deployments that implement
input and approval controls through their existing non-provider handlers. An
uncertain or unverified cancellation must never be treated as refused.

## Changes in detail

- Add optional `:provider-control-kinds` to the typed service ports. With no
  selection, the existing configured pair continues to handle input,
  approval-decision and running cancellation.
- Recognize the trusted cancellation proof reader's explicit
  `:anomalies.job-control/not-dispatched` result. Refuse only a queued terminal
  cancellation with that confirmation under the existing write fence. A
  running cancellation still performs its normal current-authority dispatch.
- Fence provider proof reads on the live service, since a proof reader may
  reconcile previously admitted effects.

## Testing plan

Job-service control and provider-control tests cover the default and selected
provider kinds, invalid configurations, terminal confirmed absence, active
dispatch, lost reply recovery, and closed-fence refusal.

## Deployment plan

No changes are required for existing deployments. A cancellation-only deployment
can select its supported kinds. Only an adapter that confirms no dispatch or
admission may return the explicit absence subtype.

## Related issues and PRs

- Refs #2515.
- Base: main.
- Prerequisite for #3124, with no hosted environment dependency.

## Checklist

- [x] Focused synthetic tests pass.
- [x] Adversarial and rules reviews complete.
- [x] Normal pre-commit checks pass.
