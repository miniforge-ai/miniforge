<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(artifact): publication checks that need the owner's hooks

## Overview

This PR adds the three publication storage checks that need hooks from the
adapter's owner. A check whose hook a target lacks is unrun. The local
directory passes two of them; the third needs another identity, so its
test leaves it unrun. API surface class 1: in-process
protocols and EDN values.

## Motivation

The four checks that need nothing from the owner came in #3209, which left
these three for this PR, to keep within the size budget. Need 3 of the
[hosting-target contract](../architecture/hosting-target-contract.md) says
a published artifact is never rewritten, and a tenant workload never
writes. An adapter qualifies only by passing every check.

## Layer

Application: a test fixture in the `artifact` component, and one
integration test.

## Changes in Detail

1. `publication_conformance.clj` and `publication_conformance/trial.clj`:
   1. `:check/records-survive-a-restart`, with `:reopen`: a record is there
      in a storage opened after it was stored. It is there too in one opened
      before, which had found nothing under its id. Neither lets it be
      replaced.
   2. `:check/cut-off-storage-is-an-anomaly`, with `:disconnect!`: a
      storage that cannot reach its records answers an anomaly to each
      read, listing and store, and so does one opened since. A stored
      record never reads as absent, nor a listing as empty. The record is
      read and listed before the cut-off, so a storage that answers from
      what it read before is found.
   3. `:check/write-refused-to-others`, with `:write-as-other!`: another
      identity can neither replace a record nor store a new one.
2. `interface.cljc`: the three hooks, and `publication-write-refused`, what
   `:write-as-other!` returns when the target refused the write.
3. `publication_directory_conformance_test.clj` (project `miniforge`): the
   local directory over a temporary folder. Cutting it off replaces the
   folder with a file. The check that needs another identity is unrun, as
   the test has only one.
4. `hosting-target-contract.md`: need 3 names the publication fixture.

### Decisions

1. **A check without its hook is unrun, not passed.** The in-memory fake has
   none of the three, so it cannot qualify a target.
2. **The restart check asks a storage opened before the record was
   stored.** A storage that caches a miss would otherwise pass.
3. **A refusal is a value the hook returns.** Each adapter refuses another
   identity in its own way, and the check cannot know how.

## Testing Plan

1. In `publication_conformance_test.clj`:
   1. The in-memory fake passes the four checks it can run, and the three
      that need hooks are unrun.
   2. 40 broken storages each fail the checks that cover their fault, and
      no others. The 17 new ones replace what was stored before they were
      opened, miss it, or keep a miss. Others read or list nothing when cut
      off, answer what they read or listed before, guess what is there, or
      let another identity write.
2. Nine deliberate changes to the three checks were each caught by a test.
   Each dropped one condition: the storage opened early, the reopened one
   when cut off, the kept record, the refused creation, the unused id's
   read, the holding's kept record, the store under a new id, the read
   before the store, and the read and listing before the cut-off.
3. The directory test runs in the project's integration suite.

## Deployment Plan

Nothing calls the fixture outside tests.

## Related Issues/PRs

1. #2734: the issue this is part of. #2748: the contract.
2. #3209: the four checks that need no hooks.

## Follow-ups

1. A fixture for the mutable `ArtifactStore`, once its promises are written
   down.

## Checklist

- [x] Added or updated tests.
- [x] No default behavior changes.
