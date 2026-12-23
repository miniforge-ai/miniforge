<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-service): fail closed when write readiness is unknown

## Overview

Part of #2508, stacked on the submit wiring in #2870.

## Motivation

The old readiness check asked only whether the store could answer a read. A hosted service
needs positive evidence for store writes and resolved worker ownership.

## Changes in Detail

- Require the composition to supply bounded probes for durable store writes and worker ownership.
- Check readiness before admission and again before an execution claim. Keep inspect and events
  available from the same authoritative store even while it cannot take writes.

## Testing Plan

Run the job-service brick suite. The regressions cover read-only storage, ownership loss after
queueing, continued reads and readiness recovery.

## Deployment Plan

Deployments must supply both probes. The composition must establish ownership separately and
provide evidence from the real store. Once started, a worker still needs its own ownership fence
at any external effect boundary.
