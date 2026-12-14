<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-service-http): schedule scoped control reconciliation

## Overview

Part of #2508. The hosted supervisor can process control candidates
through the same bounded and fenced scheduler as admission recovery.

## Motivation

Applied effects and unresolved queued controls can outlive a process.
The trusted service needs a way to recheck them as readiness returns.

## Changes in Detail

A recovery page may carry an exact control ID alongside the scoped run ID.
Pass control candidates to the configured trusted reconciliation callback
and check readiness between candidates. Keep the page cursor when a
write interruption prevents processing its remaining candidates.

## Testing Plan

Run the job-service lifecycle and HTTP integration namespaces.
The lifecycle fixture holds readiness false, feeds an oversized page,
then checks delivery of the exact control candidate and its report.

## Deployment Plan

Configure a bounded control candidate source and a :reconcile-control!
callback. The callback receives the service and exact scope, run ID and
control ID. Route durable mutations through the supplied service's write
fence. The callback can delegate to the trusted provider, pre-start cancellation,
or application acceptance reconciliation appropriate to the stored control.

## Dependencies

- #2888 supplies the hosted composition and fenced recovery scheduler.
