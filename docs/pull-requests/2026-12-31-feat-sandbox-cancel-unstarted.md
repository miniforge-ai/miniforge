<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Reconcile an unstarted create after cancellation

## Overview

Close a cancelled create before any dispatch decision. Keep the
controller API in surface class 1.

## Motivation

An operator can lose a response after either history changes.
The controller must still confirm the target stopped before marking
the cancellation successful. A later operation may already have effects
that require independent reconciliation.

## Changes in Detail

Under the service lock, find the durable request and confirm both
admission events. Require exactly the original create request at the
first revision, a canonical request UUID and no resource binding.
Record and confirm its cancelled transition before
recording success on the cancellation operation. Reopen both histories
after an interrupted write. Retain the stop in the register.

## Testing Plan

Lose the response after each terminal write, reopen and retry twice.
Check both event positions, revisions and operation IDs. Try a missing
request, another action, an additional decision, provisioning and
seeding. Exercise a real worker claim against the local fake provider.
Assert zero launches before and after reconciliation.

## Deployment Plan

Only the trusted controller can invoke this step. Serialize it with
dispatch and completion. Leave every later decision pending independent
investigation and any required containment. During rollback stop
reconciliation and preserve both histories and the cancellation register.
Never infer a safe launch from a missing receipt.

## Related Issues/PRs

- [Local lifecycle](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Cancellation history](https://github.com/miniforge-ai/miniforge/pull/3794)

## Checklist

- [x] Confirm the target transition before completing cancellation.
- [x] Preserve the stop after both acknowledgments.
- [x] Withhold a verdict on later work.
