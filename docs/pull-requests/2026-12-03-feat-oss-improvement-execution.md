<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: Execute catalog experiments through the software factory

## Overview

Turn a catalog mechanism into a bounded implementation, an independently checked PR, and a durable product outcome.

## Motivation

Discovery needs an implementation path with durable ownership, review, and adoption evidence. Builders must not hold
catalog or PR write authority.

## Changes in Detail

Depends on #2579. Checkpoint an attempt before emitting its work request. A separate builder runs the existing
canonical SDLC through OpenCode and OpenRouter. Disable root and child PR publication. Preserve the attempt identity,
provenance, configured model, and actual pinned starting revision.

The builder creates one normally hooked commit whose tree matches the reviewed tree. Hooks receive no provider or
workflow credentials. Export that commit as a Git bundle. A fresh trusted publisher imports the bundle as data and
validates its identity, scope, direct parent, and head. It never runs candidate code or hooks. Reuse the existing
committed-release publisher without a post-push amend.

Compare independent baseline and candidate receipts with identical tests and positive assertion totals. Require normal
CI, the latest current-head Copilot approval recommendation, and resolved threads. Preserve a head-bound adoption receipt
before a governed merge. After publication starts, errors retain the lane even when an immediate branch lookup is empty.
Unknown publication remains recoverable; definite failures before publication can release the lane.

Verify every fetch and push destination. Pin the GitHub repository and API host, and remove inherited Git repository
overrides. This protects
publication from caller defaults and hook environments. Generic OSS facts remain separate from these product outcomes.

```mermaid
flowchart TD
  Controller["Catalog controller"] --> Builder["Read-only builder"]
  Builder --> Publisher["PR publisher"]
  Publisher --> Tests["Frozen experiments"]
  Publisher --> Review["CI and review"]
  Tests --> Controller
  Review --> Controller
```

## Testing Plan

Run catalog policy, execution, context, merge lifecycle, and publication tests. Real Git fixtures verify normal hooks,
credential removal, reviewed-tree identity, remote routing, bundle transfer, and rejection of another branch.
The publisher test refuses any attempt to execute the factory or recommit candidate code. It also rejects runtime
handles supplied by a worker. Run the hosted implementation and inspect the resulting catalog evidence before enabling
the schedule.

## Deployment Plan

Merge the execution and operations layers after current-head checks and review. Run one hosted cycle manually, inspect
its implementation or table outcome, then enable scheduled operation.
