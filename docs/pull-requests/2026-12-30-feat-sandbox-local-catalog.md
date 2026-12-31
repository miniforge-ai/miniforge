<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Read authorized local definition summaries

## Overview

Connect the catalog command to the private definitions route.
The client checks the entire projection before displaying it.

## Motivation

A local operator needs to review available definitions without
receiving credentials, private data sources or counts of hidden objects.

## Changes in Detail

Advertise catalog support only for an installed route. Bind each row
to the authenticated tenant and project. Ask for a current decision
on the exact definition and dataset before selecting its public summary.
Hide denied rows. Withhold the entire result when a decision is unavailable.

The local profile supports up to 32 visible summaries within the
configured byte limit. Refuse an oversized response without truncation.
Reject duplicate project, definition and version combinations, unknown
fields, unsupported data profiles and malformed JSON.

## Testing Plan

Sign a real capabilities exchange and definition request against
the local handler. Change access on the same connection settings.
Check a hidden row, a substituted project, a foreign tenant and
unavailable authority. Supply duplicate fields, a second document,
private fields and more definitions than the local profile supports.

## Deployment Plan

Register the route only for a bounded, trusted installation inventory.
Supply a current decision for project discovery, definition visibility
and dataset access under the same lock used for authenticated delivery.
Pass the complete object binding to the decision function. Keep private
configuration outside the summary. A catalog read grants no plan,
launch or runtime access. To roll back, withdraw the route and retain
the inventory and pending operations.

## Related Issues/PRs

- [Definition resolution](https://github.com/miniforge-ai/miniforge/issues/3166)
- [Local lifecycle](https://github.com/miniforge-ai/miniforge/issues/3167)

## Checklist

- [x] Require explicit service registration and negotiated support.
- [x] Check authorization before disclosing each definition.
- [x] Reject malformed responses without returning partial data.
