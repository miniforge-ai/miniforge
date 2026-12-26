<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Verify a report against its protected receipt

## Overview

Verify the exact redacted Sandbox report bytes and the supplied evidence
for one run. Keep malformed and incomplete reports distinct.

## Motivation

A list of successful checks can hide an omitted denial test. Another
target's evidence can look correct when only the check name matches.
Require the entire frozen inventory and independent reference bindings.

## Changes in Detail

- Hash a private copy before reading one data-only UTF-8 EDN map.
  Restrict the reader to the three collection levels needed in v1.
- Require the exact supported version and closed report and row fields.
  Keep optional descriptive metadata outside the qualification decision.
- Match the full run header and every scope, check, expectation and
  source. Reject duplicate or unused references and foreign evidence.
- Return an anomaly for invalid input and :incomplete for a recorded
  failure or unrun check. Only a fully matched set of passing checks
  yields :verified-rows.

## Testing Plan

Use synthetic bytes and independent in-memory fixtures. Exercise malformed
UTF-8, tags, duplicate keys, trailing forms, depth and size limits, altered
bytes, timestamps, missing evidence, reference reuse and target substitution.
Retain failed and unrun checks. Run opt-in and lifecycle regressions.

## Deployment Plan

API surface class 1 uses trusted in-process EDN. The existing N6
sandbox/v1.0 report remains the interchange format. Set a byte limit
before reading or allocating. Supply plain maps from an independent
protected receipt. Freeze the target and inventory before exercising
the system. Pin the report digest outside the report. Resolve each
reference against protected records and verify private correlations
before constructing its exact run and row binding.

The caller still checks the required A1–A10 coverage, denials before
successes, withdrawal, residue, failures across attempts and release
eligibility. A matching subset cannot qualify a product or a provider.
Keep qualification disabled if the verifier is removed.

## Related Issues/PRs

- [Sandbox service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [N6 amendment](https://github.com/miniforge-ai/miniforge/pull/3178)

## Checklist

- [x] Keep private evidence outside the report and diagnostics.
- [x] Preserve synthetic, real local and hosted target distinctions.
- [x] Keep default products and release behavior unchanged.
