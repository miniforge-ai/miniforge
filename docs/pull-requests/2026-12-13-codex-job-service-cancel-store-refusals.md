<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(job-service): classify cancellation persistence refusals

## Overview

Part of #2508. Report pre-start cancellation persistence failures through
the same service errors as acceptance and provider reconciliation.

## Changes in Detail

- Report an unknown run as `:not-found` and a known unavailable store as
  `:not-write-ready`.
- Map append revision races to `:stale`, preserving the committed control
  status until a subsequent pass applies or verifies it.
- Classify history-read unavailability during verification.

## Testing Plan

Run `clojure -M:poly test brick:job-service`. The cancellation tests
simulate read outages and failed appends in both reconciliation phases,
check the persisted history, and retry successfully.

## Deployment Plan

The existing supervisor callback receives the normalized service errors.
