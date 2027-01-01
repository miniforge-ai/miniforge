<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Reconcile orders reset and clone

## Overview

Use the pinned application adapter to restore an approved allocation
or seed a separate one from the original baseline. These internal
service functions use API surface class 1.

## Motivation

A reply can disappear after the application commits the change. Operators
need to confirm the exact revision without submitting the write again.
A copy requires independent authority, storage and credentials.

## Changes in Detail

Require explicit confirmation and a distinct ticket for reset. Check
quiescence, access and the requested revision. Check the source read
and destination create decisions independently for clone. Match both
workloads, installation pins, storage identities and plans. Stop the
sequence when either service loses its lock. Confirm each result with
a fresh application challenge. Check the separate cancellation
register entry for the reset or clone as well as both allocations.
The clone operation belongs to the source journal. Require the
authority callback to bind it to this exact request. Include the same
operation UUID in the durable destination claim. Check both service
locks before continuing from any nested authorization callback.

Recheck cancellation of the action and each allocation between policy
callbacks. Require both locks before reading storage identity. Check
the same cancellation entries around data authorization before claiming
a destination or retaining reference data.

## Testing Plan

Change the ticket, policy, revision, credential, storage, pod and project.
Drop the lock after the first authorization or source storage lookup.
Lose a successful response and retry the same request. Check that the
application saw only one write and the source remained unchanged.
Withdraw authority before reading and recover after reauthorization.
Cancel an admitted reset before the write and an admitted clone before
a later read. Cancel the source inside the final authorization callback.
Try to adopt an earlier copy with a different operation UUID after
cancellation. Drop the destination lock inside a source permission check.
Verify the worker refuses each case. Change the orders before reset
and verify the original rows through the independent read. Check that private input fits the
provider limit of 509 bytes.

## Deployment Plan

For reset, advance the authority counter before any change in writer
quiescence or permission. Check the pinned revision through handoff.
For clone, bind the earlier access expiry as the pair deadline.
Both clocks must leave time for the destination command, including
after the last callback. Pass that deadline to the provider.
Keep one shared authority counter across the pair. Pin its positive
revision before checking permissions. Advance the counter under the
service locks before changing permissions, storage or installation
identity on either side. Maintain this rule through journal writes
and application dispatch, including loss and restoration inside
callbacks. Check both identities around the data decision and
again before handoff. A changed revision
invalidates the pair for this attempt. Never reset or reuse a revision.

Keep the adapter internal. Bind the service locks, authority callbacks
and independent inventory before dispatch. Keep access closed until
operation verification and a fresh access decision. For rollback stop
new work and retain both journals, credentials and data receipts for
reconciliation and separately authorized cleanup. Supply the clone UUID
as `:operation` on the internal data ports. Previous claims without that
UUID require separate reconciliation. Never infer the missing identity
or repeat the write.

## Related Issues/PRs

- [Data contracts](https://github.com/miniforge-ai/miniforge/issues/3166)
- [Local lifecycle](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Orders delivery](https://github.com/miniforge-ai/miniforge/pull/3793)

## Checklist

- [x] Require independent authority on both allocations.
- [x] Check the application after a lost response.
- [x] Prevent repeated reset and clone writes.
