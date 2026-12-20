<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(evidence-bundle): authenticate the run and original producers

## Overview

This class 1 API builds on main.
The trusted publisher joins verified admission claims with one runtime observation per attempt.

## Motivation

A declared mode cannot prove that work ran in a capsule. A new attempt must preserve the origin of earlier work.

## Changes in Detail

- Verify the admission envelope before signing observations. Reject malformed tool records and extra provenance fields.
- Verify the exact binary artifact, descriptor and producing attempt together.
- Check observed runtime IDs, classes, modes and constraint digests against protected history.
- Preserve the original producer when the controller later resumes the run.
- Scan and redact before dating the bundle. Bind the result to the run, then hash the complete signed record.
- Require independent link verification and the original observations when checking a publication.

## Testing Plan

Alter bytes, provenance and owner. Exchange runtime observations between attempts. Test mismatched scope and mode.

## Deployment Plan

The host must retain protected records and verify the actual runtime before recording an observation.
The host supplies the expected bundle ID and resolves provenance links against protected records.
This verifier rejects the optional outer signature profile until it can verify that signature independently.
This component does not qualify a provider.

## Related Issues/PRs

Uses #3077 for N6 identity and record authentication.

## Checklist

- [x] Refuse incomplete histories.
- [x] Keep historical verification separate from live authority.
