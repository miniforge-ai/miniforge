<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(control-plane) Record authenticated spec drift before refusing continuation

## Overview

Report a changed workflow spec under the current owner's identity without authorizing restore.

The controller interface is Class 1 and uses internal EDN.

## Motivation

A failed checkpoint check can indicate corruption, a superseded generation or an edited spec.
The controller needs a verified comparison before recording a mismatch.

## Changes in Detail

Keep the ordinary generation reader strict. For diagnosis, verify the selected manifest and all
other files against the original admitted spec. Return only the two hashes, status and selection.
Authenticate history and check permission before reporting drift. Recheck the comparison under
launch exclusion and retain the signed mismatch with its original owner and checkpoint reference.
A changed spec never reaches machine restoration or transfer.

## Testing Plan

Change only the spec, then corrupt other files, replace the manifest, lose permission and substitute
a superseded generation. Verify the emitted event on reopen. Confirm no start, ownership change,
permission consumption or state restoration follows the edited spec.

## Deployment Plan

Use the current spec bytes from the qualified checkpoint reader and keep checkpoint and journal
exclusion throughout inspection. Reconcile unconfirmed publication. This controller declines
changed specs and offers no override.

## Related Issues/PRs

N2 section 8.2 and N3 section 3.21 under #2859. Builds on #3324 and #3658.

## Checklist

- [x] Keep signed drift diagnostics separate from restore data.
- [x] Use the original live owner and event sequence.
