<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: Settle stale lease entries without waiting for a replay

## Overview

For issue #2506. `reconcile-stale!` settles every entry of a tenant that a replayed acquire would
reconcile now: a reservation or cleanup whose claim expired, or a cleanup left uncertain. Until
now such a key stayed stuck until someone acquired the same request again.

API surface class 1: in-process EDN.

## Layer

Application: a sweep over the ledger that reuses the reconcile path.

Base branch: `main`, once PR #2617 merges; until then this branch also carries the commits of
PR #2617 and PR #2615.

## Motivation

The issue lists an expired-claim sweep as remaining work. A controller that dies mid-provision
leaves a reservation whose claim expires; a lost provider response leaves an environment the
ledger never recorded; an interrupted cleanup leaves `cleanup-uncertain`. Each is reconciled only
when an acquire of the same request arrives, so a request no one replays holds its key, and any
environment it made, indefinitely.

## Changes in Detail

1. `reconcile/settled!` is public and observes the provider itself. It adopts a ready environment
   a lost response created, deletes what the key left behind under a cleanup intent, or releases
   the reservation. `reconcile!` is now that settle followed by the claim, as before.
2. `lifecycle.sweep/reconcile-stale!`: for each of the acting tenant's entries whose own request
   would get a `:reconcile` decision now, settle it. Each settle is receipted as
   `:environment/reconcile`, as a replay's is. It returns the key and the state the settle left,
   or the anomaly that stopped it, per entry.
3. `interface/reconcile-stale!`: any principal of the tenant may run it.

## Design Notes

The rejected option was to call `reconcile!` per entry, which settles and then claims the key
again. The sweep settles only: no one is acquiring, so a fresh reservation would be a new stuck
entry.

The decision is the acquire path's own (`lease/acquire-decision` with the entry's request), so the
sweep reconciles exactly what a replay would and leaves a claim still held to its owner.
Concurrent sweeps and replays settle an entry once: the settle applies only while the entry is
still the one read.

## Not in This PR

1. Running the sweep on a schedule. The caller schedules it, as with the orphan sweep.
2. Real-provider evidence.

## Testing Plan

1. `stale_sweep_test`:
   1. A provision whose response was lost is adopted; the requester's replay gets it with no
      second `provision!`.
   2. A reservation nothing was made for is released, with no `provision!`.
   3. A cleanup left uncertain is deleted and the entry released.
   4. A claim still held is left alone.
   5. Tenant B's sweep leaves tenant A's entries.
   6. An entry the provider cannot answer for is reported with the anomaly and left as it was.
2. The existing reconcile and takeover tests pass unchanged over the `settled!` refactor.
3. Mutation check: with each of the 5 new checks removed or inverted in turn, at least one test
   fails.
4. The agent-environment suite passes: 161 tests with 614 assertions, counting the stacked PRs'
   tests. clj-kondo and stratum-lint are clean.

Fake-provider evidence only. Receipts stay `:profile/unqualified`.

## Deployment Plan

Nothing deploys. The component is opt-in.

## Related Issues/PRs

Issue #2506 (expired-claim sweep); parent tracker issue #2439. Stacked on PR #2617.

## Checklist

- [x] Stale-entry sweep over the reconcile path, with tests and a mutation check
- [ ] CI green, Copilot threads resolved, squash-merged
