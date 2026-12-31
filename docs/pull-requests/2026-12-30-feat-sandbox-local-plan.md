<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Review a pinned local definition

## Overview

Resolve the operator's selected definition against trusted catalog
bytes and observed provider capabilities. Return the public plan for
review without issuing a grant or starting a workload.

## Motivation

A stale digest, a withdrawn permission or an altered dataset can
invalidate a previously reviewed plan. The service needs to detect
these changes before disclosing the plan again.

## Changes in Detail

Match the human, caller and tenant to the current session. Require
project discovery, read access to the definition and dataset, planning
permission and permission to use the dataset. Hide undiscoverable
objects. Refuse stale policy mappings and unknown decisions.

Check the definition, catalog, provider observations and pinned digest
on each request. Project the service names, artifact references, data
recipe, source revision, limits, isolation and access settings. Keep
the underlying content out of the response. Cost is unknown.

Bind the key to the reviewed installation, principal, person, session, source
revision and target in a protected file ledger. A retry confirms
the original record under current authority.

## Testing Plan

Decode a versioned request for the sample orders definition. Render
the review and reopen the file store. Repeat after changing the
session, controlling person, object, permissions, target, policy, input bytes, source,
verified isolation and ledger identity. Confirm the original still
works after refusals.

## Deployment Plan

This internal handler does not advertise a new route by itself.
Use it only under the local authority lock through delivery. Supply a
fresh, exact installation record, trusted display fields, pinned
store identity and the same plan binding used by create. Protect the
ledger from deletion and modification. Revalidate before launch.
Withdraw the handler to roll back and retain existing key records.

## Related Issues/PRs

- [Definition resolution](https://github.com/miniforge-ai/miniforge/issues/3166)
- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)

## Checklist

- [x] Require fresh object access on replay.
- [x] Bind the plan to the reviewed digest.
- [x] Keep provisioning separate.
