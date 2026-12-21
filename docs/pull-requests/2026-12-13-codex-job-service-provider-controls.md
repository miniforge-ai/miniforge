<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-service): reconcile provider-backed controls

## Overview

Part of #2508. A trusted supervisor can advance confirmed input,
active cancellation or approval effects through stored receipts.

## Motivation

When a provider applies a control and its reply is lost, a replacement
service needs to read the original receipt before trying the effect.

## Changes in Detail

- Bind queued provider controls to the run attempt and authorized intent.
- Reconfirm the actor, current policy and target before applying a new
  effect through the deployment write fence.
- Read existing receipts on each pass and record application and
  verification as separate transitions.
- Classify an absent run or control consistently and surface retryable
  store outages.

## Testing Plan

Run `clojure -M:poly test brick:job-service`. Tests exercise all three
control kinds, a lost reply, scope and target refusals, write fencing,
and one application across service replacement.

## Deployment Plan

Provide a trusted receipt lookup and idempotent effect adapter. The
adapter owns authority checks at effect time, including lease or
approval revisions. A trusted supervisor invokes reconciliation with
the exact stored scope, run ID and control ID.

## Dependencies

- #2886 supplies control authorization and queueing.
- #2897 supplies the domain receipt checks.
