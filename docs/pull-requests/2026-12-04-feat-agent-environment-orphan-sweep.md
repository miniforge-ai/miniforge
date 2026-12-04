<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: Sweep environments no ledger generation owns

## Overview

For issue #2506. `sweep-orphans!` finds and deletes environments a provider holds at a tenant's
ledger keys that no generation of the key's entry owns. That is what a controller leaves behind
when it passes its dispatch check, pauses, and submits after another controller moved the key on.
Each delete is by the observed UID, verified gone, and receipted.

API surface class 1: in-process EDN.

## Layer

Domain (`lease/orphan?`, the ownership rule) and application (the sweep over the ledger and the
provider).

Base branch: `main`, once PR #2615 merges; until then this branch also carries #2615's commits.

## Motivation

The issue's two-controller row has one gap left, recorded in its comments: a controller that
passes the dispatch check and then pauses can still submit. A test staging the race on `main`
shows the result: the owner's generation-1 provision lands after a rival reconciled the key,
provisioned generation 2 and released it. The owner gets `claim-lost` and deletes nothing, and a
live environment stays at a key whose entry is released. Nothing reconciles it, and the next
acquire of that key fails as `provisioning-failed` on the existing namespace.

## Changes in Detail

1. `lease/orphan?`: what the provider holds at an entry's namespace is an orphan when it carries
   a UID and a generation, and that generation is older than the entry's, or equal to it once the
   entry is released. A newer generation belongs to a reservation made after the entry was read,
   so a sweep racing a fresh acquire never deletes it. An environment with no UID, or with a
   generation that is missing or not a positive integer, was not made by this contract, whose
   generations start at 1.
2. `lifecycle.sweep/sweep-orphans!`: for each of the acting tenant's ledger entries, observe the
   namespace the key names, since a key always names the same namespace. Delete an orphan by its
   observed UID and verify it gone. Report namespaces the provider could not be asked about.
3. Each delete emits a receipt under the new operation `:environment/sweep`, with the entry's
   run and task and the orphan's UID and generation.
4. `cleanup/deleted` is public and takes the UID to delete, so the sweep reuses the lease
   cleanup's delete-and-verify.
5. `interface/sweep-orphans!`: any principal of the tenant may sweep. It returns
   `{:sweep/orphans [...] :sweep/unobserved [...]}` or the ledger's anomaly.

## Review Findings

Copilot's first two reviews raised nothing. Its third found that an environment observed with
generation 0 counted as older than any entry, so a sweep deleted it and emitted a receipt that
fails the receipt schema, which requires a positive generation. Reproduced, and a generation that
was not an integer threw. Fixed: only a positive integer generation can make an orphan.

## Design Notes

The rejected option was a provider inventory: a new protocol operation listing every namespace
this contract made. It would find environments at keys the ledger does not know, but every
provider, the Kubernetes one included, would need it. The race this closes always involves a key
the ledger has, because the claim is written before dispatch, so observing each entry's own
namespace is enough and needs no protocol change.

The sweep records nothing in the ledger. An orphan is not owned by an entry, and a sweep cut short
finds the same orphan again on the next run.

The sweep does not run on its own. The caller schedules it; an expired-claim sweep is separate
work on the issue.

## Not in This PR

1. Environments at keys the ledger has no entry for. That needs the provider inventory above.
2. Real-provider evidence. The Kubernetes provider's `observe` reports the generation label and
   its delete is UID-bound, but this PR's tests use the fake provider only.

## Testing Plan

1. `sweep_test`:
   1. The race staged as above leaves one live generation-1 environment. A sweep deletes it,
      applied, with a receipt that validates against the schema; a second sweep finds nothing;
      the key's next acquire provisions generation 3.
   2. A sweep keeps a provisioned and a cancelled environment.
   3. Tenant B's sweep leaves tenant A's orphan.
   4. A namespace the provider cannot observe is reported and nothing is deleted.
   5. A namespace labelled generation 0 at a released key is left alone.
   6. An unconfirmed delete is reported uncertain; the next sweep sends it again and confirms it.
2. `lease_test`: `orphan?` for an older generation, the entry's own before and after release, a
   newer generation, and an environment with no UID, no generation, generation 0, or a
   generation that is not an integer.
3. Mutation check: with each of the 11 new checks removed in turn, at least one test fails.
4. The agent-environment suite passes: 155 tests with 599 assertions, counting #2615's tests this branch carries.
  clj-kondo and stratum-lint
   are clean.

Fake-provider evidence only. Receipts stay `:profile/unqualified`.

## Deployment Plan

Nothing deploys. The component is opt-in.

## Related Issues/PRs

Issue #2506 (two-controller row); parent tracker issue #2439. Stacked on PR #2615.

## Checklist

- [x] Orphan rule, sweep, receipts, tests and a mutation check
- [ ] CI green, Copilot threads resolved, squash-merged
