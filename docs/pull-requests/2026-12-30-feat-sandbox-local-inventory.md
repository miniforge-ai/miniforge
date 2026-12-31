<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — List and inspect authorized local environments

## Overview

Provide read-only handlers for one consistent local inventory.
This internal step leaves route registration and client support separate.

## Motivation

A reader can inspect a permitted environment after reconnecting.
Only the holder of the current session can see the lease binding.

## Changes in Detail

Check tenant, enrollment, policy revision and each protected object.
The list hides denied rows and never probes the lease controller.
Reject unavailable decisions without releasing a partial page.
The local profile supports a single page of up to 32 visible rows.

Match the summary to the protected environment and project. Require
the detail revision to match the same row and check all public fields.
Only the existing inspection gate can add a confirmed lease pair.
This profile supports read-only detail with no previews, advertised
actions or operation history and an unknown cost.

## Testing Plan

Read as the holder and as another session. Expire the lease, withdraw
read access and return an unavailable decision. Try a foreign object,
a duplicate record, a changed revision and injected private fields.
Count calls to the lease controller and test the page boundary.

## Deployment Plan

Supply a bounded snapshot of the authenticated tenant. Protect rows
and actor mappings under the same lock through delivery. Supply
only display values cleared for the environment reader. Preserve the
snapshot version and response byte limit at the transport boundary.
The local principal signature does not authenticate a session. Omit
`:request-session` unless the adapter independently verifies that session
for this request. Never copy it from the stored actor. Without a match
the handler withholds both lease fields. Check policy availability on
the enrolled project before consulting the inventory.
Keep detailed operations and log access separately authorized.
Withdraw the handlers to roll back. No storage migration is required.

## Related Issues/PRs

- [Local lifecycle](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Current authority](https://github.com/miniforge-ai/miniforge/issues/3165)

## Checklist

- [x] Hide denied rows and counts.
- [x] Withhold unconfirmed lease information.
- [x] Check the entire visible page.
