<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(event-stream): authenticate the final workflow event

## Overview

This class 1 API builds on main. A controller can now retain signed workflow receipts in the existing durable event journal.

## Motivation

The final event includes redaction and a sequence number. Signing an earlier draft would leave these changes unauthenticated.

## Changes in Detail

- Bind the validated event under the journal lock after sequence allocation. Verify it before acknowledging the receipt.
- Encode resumes outside a phase using the reserved placeholder and payload version 1.1.0.
- Preserve the original timestamp on retry, including after reopen. Refuse a second start and a resume at sequence zero.
- Require matching run and attempt ownership. Reject pre-bound drafts.
- Check every reopened record against the expected run, event count and independently retained historical owners.

## Testing Plan

Reopen the journal across attempts and check altered events, redaction, stale history and failed acknowledgements.

## Deployment Plan

Only the trusted controller may submit drafts. It must hold launch exclusion, retain the sequence history and reconcile
uncertain writes.
Legacy event readers remain unchanged.

## Related Issues/PRs

Implements the N3 publication boundary using #3077.

## Checklist

- [x] Keep keys out of journal state.
- [x] Reject unverifiable historical records.
