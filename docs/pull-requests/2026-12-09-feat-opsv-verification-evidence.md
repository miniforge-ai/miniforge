<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: Correlate retained OPSV verification with its candidate

## Overview

Retain the successful verification lineage needed by a future N10 apply proposal.
This change does not issue a grant or enable any mutation.

## Layer

Application evidence production. Base branch: `main`.
The authority contract in #2728 is already merged.

## Motivation

The verify phase publishes the verdict and measurement records separately.
A successful verdict alone does not identify the candidate or verification attempt.
The observed candidate and the published policy have different hashes because the
published policy includes the verification summary.

## Changes in Detail

Link the successful verdict to the measured candidate, attempt, and published policy.
Bind the verdict, measurements, policy, and any environment report by artifact ID and digest.
Publish the link last so failure to retain a prerequisite cannot acknowledge the report.
Keep evidence retention separate from future proposal and grant checks.

## Testing Plan

Source Babashka passed 14 tests and 147 assertions.
The tests reopen the linked artifacts and distinguish repeated attempts with the same verdict.
They show that failed verification, a wrong policy hash, or failed measurement publication provides no success report.
Native verification fixtures also check the environment report link after finalization.

## Deployment Plan

No deployment, provider writes, grant issuance, or changes to actuation defaults.

## Related Issues/PRs

See #2728, N10 §1.6, and N7 §6.3 and §7.3.

## Checklist

- [x] Verify lineage against retained evidence.
- [ ] Complete current-head CI and review.
