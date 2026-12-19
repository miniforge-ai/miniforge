<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(ledger-store): one conformance fixture for every ledger store

## Overview

This PR adds `run-conformance` to `ledger-store`. It runs the same eight
checks against any `LedgerStore`: the three stores miniforge ships, or one a
hosting target's owner writes. It also fixes a lookup that could report a
written key as never written on Java 25. API surface class 1: in-process
protocols and EDN values.

## Motivation

Issue #2734 asks for a conformance fixture for each thing miniforge needs
from its host. Durable state is need 3 of the
[hosting-target contract](../architecture/hosting-target-contract.md). Each
store has its own tests today, so nothing shows that another adapter keeps
the port's three guarantees.

## Layer

Application: a test fixture, and a one-function fix in the file lookup. The
`job-service` project gains the `conformance` component, since it contains
`ledger-store`.

## Changes in Detail

1. `conformance.clj` and `conformance/trial.clj`: the fixture, eight checks.
   1. `:check/unwritten-key-absent`: the key reads as absent, is not listed,
      and takes no write that names a revision. It is read before the target
      is given any write, and after.
   2. `:check/writes-read-back`: two keys' newest entries read back equal,
      at the revisions their writes returned, and are listed once each.
   3. `:check/stale-write-refused`: a write naming no revision, an earlier
      one or a later one is a conflict and changes nothing. The key holds
      the same entry it held at revision 1, so comparing entries is not
      enough.
   4. `:check/revisions-only-grow`: every write gets a later revision.
   5. `:check/one-writer-wins`: eight writers name one revision at once. One
      writes and seven conflict, for a first write and for a second. Half
      of them use a reopened store when the target has one. Writers that do
      not answer within a minute are stopped, and the check fails.
   6. `:check/writes-survive-a-restart`: a reopened store reads and lists the
      entry at its revision. It takes the next write and gives it a later revision. That write is there
      too, in the original, restarted and newly opened stores.
   7. `:check/cut-off-store-is-unavailable`: a store that cannot reach its
      storage says so for a read, a write and a listing.
   8. `:check/write-refused-to-others`: another identity can neither change
      an entry nor create one. The two can be separate permissions.
2. `disk.clj`, `missing?`: a path with a file where one of its directories
   should be no longer counts as missing.

### The defect

`missing?` came with #2818. It lets a read answer "never written" without
taking a lock. It asked Java whether the file does not exist. When a file
stands where the store's directory was, Java 21 answers no and Java 25
answers yes. On Java 25 both the file and the journal ledger could then read
a written key as absent. CI runs Java 21, and Babashka runs Java 25, which is
where the new check failed.

## Testing Plan

1. The file and journal ledgers pass seven checks over a real directory. The
   eighth needs a second identity, which the test does not have, so it is
   unrun. That test forces files to disk, so it is an integration test, in
   `projects/agent-environments`. The memory ledger passes five, and the
   three that need a hook are unrun.
2. Broken stores each fail the checks that cover their fault, and no others.
   The two tables in `broken_ledgers_test.clj` list them. A regression also
   checks that stale reads or listings on the original store fail the restart check.
3. 54 deliberate changes to the new code, one at a time, were each caught by
   a test. One other was not tried: without the latch that lets the writers
   go together, the race only becomes less likely.
4. The lookup fix has no test that fails on Java 21, where the old code was
   right. Under Babashka, the cut-off check fails for both ledgers without
   the fix.

## Deployment Plan

Nothing but tests calls the fixture yet. The lookup fix takes effect with the
next release.

## Related Issues/PRs

1. #2734: the issue this is part of. #2748: the contract.
2. #2818: the lookup this fixes.

## Follow-ups

The `ArtifactStore` fixture, then the publication port and its fixture.

## Checklist

- [x] Tests written with the code
- [x] Contract updated
- [x] No new external dependency
