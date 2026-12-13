<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-run): require receipts for provider control effects

## Overview

Part of #2508. Record application-backed control effects against the exact
run attempt and queued intent.

## Motivation

Active cancellation, input delivery and approval decisions may complete
before a provider reply arrives. A retry needs correlated proof before
reporting that a control was applied or verified.

## Changes in Detail

- Keep the run attempt on a provider-backed queued control.
- Require a receipt that binds the run, attempt, control and full intent.
- Apply active cancellation and its control acknowledgement in one event.
- Keep proof and provider markers out of the public event body.

## Testing Plan

Run `clojure -M:poly test brick:job-run`. Tests cover exact application,
copied IDs, wrong attempts and intent digests, separate verification,
legacy history replay and atomic active cancellation.

## Deployment Plan

The provider reconciliation layer supplies receipts from its trusted
read and apply methods. Existing history uses its original transitions.

## Dependencies

- #2885 supplies the receipt-backed acceptance model and state helpers.
