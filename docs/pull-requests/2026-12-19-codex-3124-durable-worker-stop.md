<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Fence hosted worker authority on a durable cancellation

## Base branch and dependencies

Main. Depends on the merged supervisor and exact cancellation admission
(PRs #3110 and #3127). Addresses the worker-authority finding on PR #3124.

## Layer

Application — worker-model hosted admission and placement authority.

## Changes

- Refuse credential issuance, renewal, and new worker-record operations as soon
  as the exact placement's cancelled outcome is durable or its state is uncertain.
- Order hosted model spend claims and bearer mutations against the placement
  decision. Preserve the existing exact stop and terminal effect recovery paths.

## Validation

- Exercise live credentials and a prepared model call before and after an
  interrupted cancellation publication, before cleanup can withdraw authority.
- Inject cancellation between model preflight and its guarded spend claim.
- Run targeted tests, normal pre-commit checks, CI and current-head review.
