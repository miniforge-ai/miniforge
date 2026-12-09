<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: Record accepted artifact references on the lease ledger

## Overview

For issue #2506. `persist-artifacts!` now records every reference the artifact store accepted on
the lease's ledger entry, and a new leased read, `artifacts`, returns them. The references outlive
the environment's generation and travel with the ledger through export and restore, so a fresh
service can serve them.

API surface class 1: in-process EDN.

## Layer

Domain (the ledger rule that appends references and keeps them across generations) and
application (the persist call that records them, and the read).

Base branch: `main`. Depends on nothing open.

## Motivation

Issue #2506's export/restore row asks for the ledger and accepted artifact and checkpoint
references to move into a fresh service process. Until now `persist-artifacts!` returned the
artifact store's references only to its caller. Nothing durable kept them, so a restart or a
restore lost track of what had been accepted.

## Changes in Detail

1. `lifecycle/persisted`: after storing each path, it records the accepted references on the
   entry. The receipt still has one step per path. The caller gets the references or the first
   failure. When the ledger did not record the accepted ones, the caller gets the ledger's
   anomaly, and the receipt names it as its reason. That follows the controller's rule that a
   call never returns a result the ledger does not show.
2. `support/accepted!`: appends under the lease by compare-and-set. The check that the entry
   still admits a persist under that lease runs inside the compare-and-set, so a rival's
   release, releasing or cleanup-uncertain state, or a new generation leaves the entry unchanged
   and refuses the persist with that state's reason. With nothing accepted, it writes nothing.
3. References are kept per principal, under the principal-id of the request that acquired the
   entry (`lease/artifacts-path`). `lease/reserve` keeps them across generations, so a principal
   that re-acquires the task still lists its own, and another principal of the same tenant that
   takes the released key lists none of them.
4. `:environment/artifacts`, a new operation:
   1. Admitted where persist is (provisioned, cancelled), and after expiry, as an audit call.
   2. Principal-checked like every leased call. No live grant is needed: it is a read, like
      readiness.
   3. The entry it returns references from is read after `leased`'s checks, so it is checked
      again against the lease, state and principal. A key released and taken by another
      principal between the two reads refuses the call as `stale-lease`.
   4. Receipted under the new operation name in the receipt schema.
5. `interface/artifacts`, and `persist-artifacts!`'s docstring states the recording.

## Design Notes

The easy option was to keep references only in the receipts. It is rejected because receipts go
to a sink the controller does not read back, and export and restore carry the ledger, not the
receipt log.

References are a list per principal in the order stored, not a map by path. A path persisted
twice is two accepted artifacts.

## Review Findings

Copilot's first review raised two findings. Both reproduced: the new tests fail against the first
version.

1. `artifacts` returned references from a second ledger read that nothing checked. A rival could
   release the key and another principal take it between the call's checks and that read, so
   the old lease read the new holder's references. Fixed: the second read is checked again.
2. The compare-and-set that records references skips a stale lease and a released entry, but it
   wrote to a releasing or cleanup-uncertain entry and only then refused the persist. Fixed: the
   admission check runs inside the compare-and-set.

Checking the first finding showed a third, also fixed: references were one list per key, so
another principal of the same tenant that took a released key read the earlier principal's
references. They are now kept per principal.

## Not in This PR

1. Checkpoints. This component has no checkpoint concept; workflow checkpoints live elsewhere.
2. The in-flight call record before dispatch, which closes the cancel-vs-admitted-call window
   recorded on issue #2506. That is the next PR.

## Testing Plan

1. `artifacts_test`:
   1. Two persists record their references in order, and `artifacts` returns them. Tenant B is
      refused. Reading still works after cancel and past the request's expiry. Each `artifacts`
      receipt validates against the receipt schema.
   2. A persist with one missing path records only the stored reference and returns the failure.
   3. A persist that stored nothing writes nothing to the ledger: with the ledger down, the
      caller still gets the persist failure.
   4. With the ledger down after storing, the caller gets `ledger-unavailable`, the receipt shows
      the applied step with that reason, and no reference is recorded.
   5. A persist whose entry a rival moved before the record to released, releasing or
      cleanup-uncertain returns that state's refusal and records nothing.
   6. An `artifacts` read whose key a rival released and another principal took between the
      call's checks and its read returns `stale-lease`; with the ledger down for that read, it
      returns `ledger-unavailable`.
   7. Another principal that takes a released key reads only its own references; the first
      principal, taking the key back, reads its own again.
   8. References persisted under generation 1 are returned under generation 2 after a release and
      re-acquire, and again by a fresh controller over a store restored from an export.
2. Mutation check: with each of the 13 new checks removed in turn, at least one test fails.
3. The agent-environment suite passes: 137 tests with 530 assertions. clj-kondo, stratum-lint,
   `bb lint:malli-types:check` and `bb test:graalvm` are clean.

Fake-provider evidence only. Receipts stay `:profile/unqualified`.

## Deployment Plan

Nothing deploys. The component is opt-in.

## Related Issues/PRs

Issue #2506; parent tracker issue #2439. Builds on PR #2597 (export and restore) and PR #2602
(principal and live-grant checks), both merged.

## Checklist

- [x] Accepted references recorded, readable, kept across generations and restore, with tests
- [ ] CI green, Copilot threads resolved, squash-merged
