<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Fix: fence hosted worker authority on a durable cancellation

## Overview and motivation

Exact cancellation can publish its durable outcome before receipt storage or
provider cleanup completes. A still-live worker must lose authority to start
new operations or extend its credential at that decision.

## Base branch and dependencies

Main. Depends on the merged supervisor and exact cancellation admission
(PRs #3110 and #3127). Addresses the worker-authority finding on PR #3124.

## Layer

Application — worker-model hosted admission and placement authority.

## Changes

- Refuse credential issuance, renewal, and new worker-record operations as soon
  as the exact placement's cancelled outcome is durable or its state is uncertain.
- Order hosted model spend claims and bearer mutations against the placement
  decision. The shared gate reads the placement outcome before separate stop
  marker acknowledgment. The provider stop, cleanup and effect reconciliation
  retain their existing authority paths.

## Validation

- Exercise live credentials and a prepared model call before and after an
  interrupted cancellation publication, before cleanup can withdraw authority.
- Inject cancellation between model preflight and its guarded spend claim.
- Targeted recovery, placement, cancellation and model tests passed (58 tests,
  699 assertions). The final cancellation-fence suite passed (7 tests, 158
  assertions). The regression also reproduces on the original main sources.
- Run normal pre-commit checks, CI and current-head review.

## Deployment plan

Merge and release through the normal worker-model build. The gate uses the
existing placement records and lock domain. No schema migration or runtime
configuration change is required.

## Checklist

- [x] Implement and reproduce the regression against original main.
- [x] Pass targeted tests and adversarial review.
- [x] Pass normal pre-commit checks.

CI and current-head Copilot review remain the merge gates.
