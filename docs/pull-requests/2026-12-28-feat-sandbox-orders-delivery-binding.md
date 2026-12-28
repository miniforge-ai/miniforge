<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Confirm the admission behind an orders seed ticket

## Overview

Give the trusted local service a class 1 lookup for the original seed
ticket, recorded lease and provision grant ID. Keep these fields private.

## Motivation

An acquisition receipt survives revocation so a cleanup worker can still
find the environment. A seed worker also needs the original session,
current permissions and the approved plan.

## Changes in Detail

Confirm the indexed intent and its signed provision decision. Require a
successful first acquisition or a matching reconciliation. Under operation
ownership, confirm the exact effect on disk. Check the current grant and
live inputs under the grant lock. A busy owner withholds the binding.

Derive the ticket from the admission and observed lease. No new grant,
provider call, reconciliation or mutation of the operation occurs here.

## Testing Plan

Run the delivery binding integration tests under the agent-environments
project with private file stores. Replace the admission store during grant
confirmation and verify that the lookup refuses delivery.

Check missing, failed and uncertain acquisitions. Reopen after independent
reconciliation and compare every ticket field. Test both busy locks, failed
confirmation, changed permission, a different session, expiry and revocation.

## Deployment Plan

Keep the service fence through the lookup. Supply the current policy,
revalidated plan and authenticated context. Independently confirm the live
workload and authorize each data action at handoff. Withhold delivery if
the binding cannot be confirmed. Roll back by stopping delivery and keeping
the original operation and grant stores for recovery.

## Related Issues/PRs

- [Standalone authority](https://github.com/miniforge-ai/miniforge/issues/3165)
- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)

## Checklist

- [x] Keep recovery possible after revocation.
- [x] Reject a second session and recheck the original grant.
