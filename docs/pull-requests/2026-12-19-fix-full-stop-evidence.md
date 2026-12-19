<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Keep full-stop evidence bound to its request

## Overview

Match each full-stop observation to the exact request it answers. This is
evidence collection only. It does not grant authority or stop a workload.

## Motivation

An action ID alone cannot distinguish retries. A later result could erase an
earlier failure and its unresolved effects. Ordinary executions can omit
the action type. They must not answer a full-stop request.

## Changes in detail

- Require the same workflow scope, UUID, identity digest and action ID.
- Require the execution's event parent to identify the request.
- Retain the request event ID on each record. Require a distinct execution
  event ID for each observed outcome. Pending requests have no execution ID.
- Preserve each linked observation. Keep the request's original approval.
- Keep ordinary action matching compatible with existing executions.

## Testing plan

Reverse the order of two responses to the same action. Verify that each
request retains its own result and state. Check missing parents, wrong runs,
changed digests and ordinary results. Exercise the legacy collector and schema.

## Deployment plan

No change to the journal or controller. A stop without a matching observation
remains pending. An execution is not proof of authorization.

## Related PRs

PR #3137 adds the workflow-scoped request to the current journal. Its eventual
completion must reference that event, including when publication is retried.

## Checklist

- [ ] Run both runtimes and hosted checks.
- [ ] Verify both reviews on the signed change.
