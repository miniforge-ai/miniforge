<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(cli) Mark local workflow and evidence history as unverified

## Overview

Explain the limits of local history in workflow status and evidence views.

## Motivation

A local event can claim a successful run in governed mode. A bundle can pass the content hash check.
Neither view holds the protected admission, attempt history and provider observations required to verify execution.

## Changes in Detail

Use the CLI catalog to label the history shown by `status`, `workflow status`, `evidence list` and `evidence show`.
Keep the recorded outcome visible. Explain that the local view cannot confirm the admitted mode or the actual runtime.
Leave the stored events, bundle contents, export formats and execution paths unchanged.

## Testing Plan

Render a status summary and workflow history with untrusted mode and key fields.
Show and list a bundle with a valid content hash and untrusted runtime claims.
Check that the outcome and notice appear without exposing the supplied provider or key values.
Retest evidence export.

## Deployment Plan

This change affects human-readable CLI output only. No credential or deployment change is needed.

## Related Issues/PRs

Covers the local history display requirement in N5 under #2859. Follows #3174.

## Checklist

- [x] Preserve refusal handling for invalid evidence.
- [x] Keep provider details and signing references out of the notice.
