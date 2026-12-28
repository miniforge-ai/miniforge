<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Pin the local orders evidence inventory

## Overview

Check local orders reports against the reviewed N6 inventory. This API
surface class 1 verifier extends the generic receipt checks for one profile.

## Motivation

A shortened inventory can agree with a shortened report. An independent
reviewer also needs to establish when each control ran. The order in which
a publisher lists the rows says nothing about when the observer saw them.

## Changes in Detail

Pin the exact UTF-8 inventory bytes. The 61 controls cover A1 through A10,
including a denial and an authorized exercise for each of 14 operations.
Require the protected inventory and report to agree with the pinned version.
For a complete report, compare the independent sequence of evidence
references with the four phases. Denials precede exercises, followed by
withdrawal and residue checks. Rows within one phase may arrive in any order.

## Testing Plan

Use generated test records. Remove a control from both inputs, change its
source, replace the target or inventory revision, and reorder observations.
Check that failed or unrun controls remain incomplete.

## Deployment Plan

Freeze the target, capability list, versions, configuration and independent
observers before a run. Record the observation sequence independently
under the same run identity. Verify private correlations before passing
the receipt to the verifier. Treat an unavailable inventory as a refusal.
Keep other profiles separate. Preserve original records on rollback.

No target has been qualified by these tests. Verified rows are only one
part of the release decision.

## Related Issues/PRs

- [Standalone service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Report verification](https://github.com/miniforge-ai/miniforge/pull/3500)

## Checklist

- [x] Reject a shortened inventory even when all supplied rows pass.
- [x] Bind chronology to protected evidence references.
