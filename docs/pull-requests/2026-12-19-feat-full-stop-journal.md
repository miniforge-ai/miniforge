<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Journal a full-stop request for one workflow

## Overview

Accept a full-stop request as a current N3 §3.15 audit draft. A receipt
acknowledges persistence only. It cannot grant permission or establish a stop.

## Motivation

The control plane needs to distinguish a durable request from an attempt
that failed during an audit outage. A legacy notification is insufficient.

## Changes in detail

- Match the target UUID to the workflow scope. Require an identity digest.
- Preserve operator, listener, approval, justification and action identity.
- Refuse requests that include a result or arbitrary control parameters.
- Keep the ordinary control executor closed to full stop.

## Testing plan

Reopen a temporary journal. Replay the same request, then change its action
ID under the same event ID. Verify that only the first receipt exists.
Check invalid inputs, secret redaction and ordinary role denial on both runtimes.

## Deployment plan

No controller dispatch or provider actions. This change covers request audit
only. Completion audit and evidence collection require separate verification.

## Related PRs

PR #3134 checks live authorization. Audit records do not replace that check.

## Checklist

- [ ] Verify both runtimes and hosted CI.
- [ ] Resolve all findings and check both reviews on the signed commit.
