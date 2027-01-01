<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Render separate Sandbox evidence reports

## Overview

Render one redacted N6 report per run through the class 1 lifecycle interface.

## Motivation

Readers need to distinguish a missing observation from an omitted check.
A synthetic run cannot supply missing evidence for a local run.

## Changes in Detail

Match protected rows and explicit gaps to the frozen inventory. Emit the
checks in inventory order and hash the original UTF-8 bytes. Reopen those
bytes with the existing independent verifier before returning them.

## Testing Plan

Exercise separate targets, altered records, duplicate and missing checks,
invalid labels, byte limits and digest tampering. Use fixtures to verify
all 61 local orders checks and retain a failure with missing evidence.

## Deployment Plan

Supply redacted inputs from a trusted observer. Protect the digest,
evidence records and observation order separately. Do not infer control
order from row order or qualification from the output. To roll back, stop
writing reports and retain the existing reader and protected material.

## Related Issues/PRs

This change supports the [local lifecycle](https://github.com/miniforge-ai/miniforge/issues/3167).

## Checklist

- [x] Preserve failures and explicit gaps.
- [x] Require independent evidence for every passing row.
- [x] Keep the report format and verification contract unchanged.
