<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Read the local inventory from an enrolled client

## Overview

An authenticated operator can list visible environments and inspect
one by ID. The installed service can offer these actions and plan
review alongside catalog and operation reads.

## Motivation

An operator returning after a disconnect needs the current revision.
Only the authenticated holder of a confirmed live lease should see
its ID and generation.

## Changes in Detail

Validate the entire response before showing any rows. Enforce the
local page size, exact display fields, distinct IDs and complete lease
pairs. Check inspection against the requested environment.

Bind each enabled handler to the operator and session under the
service lock. Require current policy, tenant and target for each
request. Recheck the selected action before invoking a handler.
Honor separate decisions for catalog objects and inventory entries.

## Testing Plan

Exchange signed requests through the handler. Try a denied object,
wrong environment, oversized page, duplicate key, malformed ID,
partial lease and undisclosed fields. Check session mismatch, stale
policy, visibility withdrawal and a mutation sent to a read handler.

## Deployment Plan

Enable only installed handlers for a qualified local target. Supply
the verified session from the registration, protected stores and a
fresh policy snapshot under the authority lock. Use the session targets
or supply matching per-row `:targets` with each object’s creator. Refuse
callback results after lock loss, including during plan and create. Use
the current project unless policy-project is explicit. Retain it for
policy checks after plan withdrawal. Use trusted display fields and
independent operation and lease decisions. Bound the tenant inventory
and hold the lock through delivery. Disable the added routes to roll
back. No state migration is required.

## Related Issues/PRs

- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Authorization](https://github.com/miniforge-ai/miniforge/issues/3165)

## Checklist

- [x] Negotiate each installed action.
- [x] Reject malformed or mismatched responses.
- [x] Recheck permissions at dispatch.
