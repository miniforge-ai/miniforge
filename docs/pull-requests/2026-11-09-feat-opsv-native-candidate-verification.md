<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(opsv): retain original-bound native candidate verification

## Overview

API surface class 1: read-only candidate environment comparison using the
predeclared contract and acknowledged original baseline.

## Motivation

N7 §6.3 requires candidate verification without adopting observed differences as
expectations. Native trials need this comparison before load creation and after
verified termination and cleanup, while candidate configuration remains applied.
Baseline restoration verification alone cannot establish candidate conformance.

## Changes in Detail

Reuse one native acquisition pipeline, current retained plan admission,
protected reporting factory and drift lineage for both comparison stages.
Choose candidate versus rollback comparison through code-owned definitions,
not caller flags. Preserve the original, raw observations, semantic comparison
and acknowledged references. A match proves neither SLOs nor scaling stability,
load termination, whole-trial recovery or execution authority.
Both the public API and internal recovery caller enter the same bounded schema
check before reading retained state. Only then can a matching plan and provider
binding authorize an observation.
Capture uses each stage's predeclared replica bounds. Candidate limits do not
inherit rollback limits, and baseline recovery still requires original desired replicas.

## Testing Plan

Use actual retained originals and independently approved plans with simulated
HTTP. Pin declared candidate changes, unrelated drift, foreign roots, replacement
replicas, stale bindings, publication refusal and protected provenance. Prove
rollback comparison remains distinct. Cover the candidate upper bound with
a scaled ReplicaSet fixture. Count retained plan reads on both internal and
public paths: an unexpected approval field must cause zero reads. This
regression detected two reads before the shared admission fix. Exercise both
consuming products, source runtimes and the isolated package.

## Deployment Plan

No live reads, effects, credentials, traffic or experiment activation authorized.

## Related Issues/PRs

Builds on the validated native recovery chain. Integrate merged main and satisfy
all current-head gates before publication and owner merge.

## Checklist

- [x] Implement read-only native candidate comparison and retained proof.
- [ ] Validate source, consuming products, package and meaningful faults.
- [ ] Complete adversarial and applicable standards review.
- [ ] Signed commits, current-head full review, all CI and owner merge.
