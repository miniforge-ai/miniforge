<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(evidence-bundle): authenticate the run and original producers

## Overview

The trusted publisher joins verified admission claims with one runtime observation per attempt.

## Motivation

A declared mode cannot prove that work ran in a capsule. A new attempt must preserve the origin of earlier work.

## Changes in Detail

- Verify the exact binary artifact, descriptor and producing attempt together.
- Check observed runtime IDs, classes, modes and constraint digests against protected history.
- Preserve the original producer when the controller later resumes the run.

## Testing Plan

Alter bytes, provenance and owner. Exchange runtime observations between attempts. Test mismatched scope and mode.

## Deployment Plan

The host must retain protected records and verify the actual runtime before recording an observation.
This component does not qualify a provider.

## Related Issues/PRs

Uses #3077 for N6 identity and record authentication.

## Checklist

- [x] Refuse incomplete histories.
- [x] Keep historical verification separate from live authority.
