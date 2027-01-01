<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(opsv): retain native load quiescence evidence

## Overview

API surface class 1: retain protected, acknowledged native load-quiescence
observations before owned-resource cleanup removes the live Pod.

## Motivation

N7 §5.5 requires termination, cleanup and baseline recovery to be verified
separately. Resource absence and mutation acknowledgements cannot prove worker
termination. Retain the actual observation while it remains available.

## Changes in Detail

Read the independently admitted plan. Check the cluster and namespace
before and after reading the owned Pod. Classify the observed worker state.
Publish a protected verification-report artifact with run, attempt, plan,
creation receipt and evidence lineage. Retain unresolved observations without
turning them into successful termination claims.

## Testing Plan

Use real retention, native ownership, protected artifacts, journal and evidence
with simulated HTTP. Cover inert and terminated workers, unresolved state,
foreign identities, publication refusal and protected findings. Run strict
design checks, consuming products and source/isolated-package tests serially.
The recorded observation must match the protected published artifact and
carry an acknowledged evidence reference. A missing acknowledgement must
leave the observation unresolved.

Inject timeouts and I/O failures into each physical-root check. Retain a
sanitized failure with the same plan and workflow lineage, never a partial
Pod observation. Direct and wrapped interruptions and fatal errors must
escape instead. Admission and publication remain outside this conversion.

## Deployment Plan

Read-only cluster access in the implementation; no live access is authorized.

## Related Issues/PRs

This read-only operation uses the shared Pod observation deadline in
[#3829](https://github.com/miniforge-ai/miniforge/pull/3829). It grants no
permission to stop or remove the load resource in
[#2499](https://github.com/miniforge-ai/miniforge/pull/2499).

## Checklist

- [x] Implement read-only quiescence evidence retention.
- [ ] Verify the source and isolated package against the current parent.
- [ ] Complete adversarial and applicable standards review.
- [ ] Signed commits, current-head full review, all CI and owner merge.
