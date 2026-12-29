<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(evidence-bundle) Authenticate original phase outputs across workflow attempts

## Overview

Link every retained phase completion to its signed receipt and the descriptors and bytes of its outputs.
Use the original producing attempt even when a resumed workflow repeats a phase.

## Motivation

A bundle can name an artifact UUID while the corresponding store returns another valid record for that UUID.
A repeat of the same phase can also hide the first producer from a view that keeps only the latest result.

## Changes in Detail

Require the controller to supply ordered completion receipts and all their outputs.
Check each event against its protected owner. Verify each descriptor and its exact bytes under that same owner.
Accept inputs only from earlier verified phases in this run. Reject duplicate identities and missing or extra outputs.

Include each event and descriptor digest in the sealed bundle. Match the latest completion of each phase
to the bundle projection and check event ranges. Repeat verification when reopening the bundle.
Continue to require independent verification of history completeness and other external links.

## Testing Plan

Use two attempts that both complete verification. Check that the second can use the first attempt's artifact.
Substitute another valid descriptor, change bytes, alter a receipt and try to assign the first output to the second owner.
Test omitted phases, incorrect ranges, unresolved inputs and cycles.

## Deployment Plan

Use this controller profile only where the phase completion is the creation event.
Keep original descriptors, immutable content and completion history for the bundle's lifetime.
Pass explicit empty collections when there are no phase receipts or outputs. Keep unsupported histories unverified.

## Related Issues/PRs

Implements phase and artifact joins in N6 sections 2.15 and 3.2 after #3174 and #3097.

## Checklist

- [x] Recheck signed records against their original attempt.
- [x] Retain earlier provenance across a repeated phase.
