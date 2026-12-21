<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(artifact): a conformance fixture for publication storage

## Overview

This PR adds the four checks that every adapter of the `PublicationStorage`
port must pass and that need nothing from the adapter's owner. The
in-memory fake passes them. API surface class 1: in-process protocols and
EDN values.

## Motivation

Issue #2734 asks for a port, a fake, a local adapter and a conformance
fixture for each thing miniforge needs from its host. Published artifacts
are part of need 3 of the
[hosting-target contract](../architecture/hosting-target-contract.md). An
object store then qualifies by passing these checks.

## Layer

Application: a test fixture in the `artifact` component.

## Changes in Detail

1. `publication_conformance.clj` and `publication_conformance/trial.clj`: the
   fixture. Each check gets a fresh target and uses ids of its own.
   1. `:check/unstored-record-absent`: an unused id reads as nil and is not
      listed.
   2. `:check/records-read-back`: records read back byte for byte, one of
      16 MiB included, and are listed once each. They stay the same when the
      caller changes an array it stored or read.
   3. `:check/rewrite-refused`: storing the same record again, and then
      another one, is answered `:exists` and changes nothing.
   4. `:check/one-creator-wins`: eight callers store under one id at once,
      half of them over a reopened storage when the target has `:reopen`.
      One is answered `:created`, and its record is the one stored. Callers
      that do not answer within a minute are stopped, and the check fails.
2. `interface.cljc`: `run-publication-conformance`.
3. `conformance`: `at-once`, as on branch `feat/conformance-at-once`, which
   merges first. This diff then loses those lines.

### Decisions

1. **The race reads nothing back unless every caller answered.** A caller
   still storing may hold a lock or a connection that a read would wait
   for. The check then fails without reading.
2. **Each step of a check is its own `let` binding.** The order of the
   calls is then the order of the bindings, not the order of a map's keys.
3. **The checks that need the owner's hooks come in the next PR.** Those
   are reopening, cutting off, and writing as another identity. That PR
   also runs the fixture over the local directory and updates the contract.
   With them here, this PR was over the size budget.
4. The checks do not cover a stored record whose id cannot be named. Only an
   adapter's own tests can make one.

## Testing Plan

1. In `publication_conformance_test.clj`:
   1. The in-memory fake passes every check.
   2. No result quotes a record.
   3. Racing callers that never answer, and keep what a read waits for,
      fail the race check within its deadline. The other checks still run.
   4. 24 broken storages each fail the checks that cover their fault, and
      no others. The one that replaces a record quietly does so only when
      a record was there. A caller that lost the race then writes last, so
      the race check fails on every run.
2. Removing the guard before the race's read-back fails test 1.3: the
   check waits on the lock.
3. An earlier version of this branch had seven checks. Then, 50 deliberate
   changes to the fixture were each caught by a test. The checks were
   rewritten since, and only the change in item 2 was run on this version.

## Deployment Plan

Merge after `feat/conformance-at-once`. Nothing calls the fixture outside
tests.

## Related Issues/PRs

1. #2734: the issue this is part of. #2748: the contract.
2. #2952: the shared runner. #3027: the port.
3. Branch `feat/conformance-at-once`: `at-once`, in a PR of its own.

## Follow-ups

1. The three checks that need hooks, the local directory's run of the
   fixture, and the contract's description of it.
2. A fixture for the mutable `ArtifactStore`, once its promises are written
   down.

## Checklist

- [x] Added or updated tests.
- [x] No default behavior changes.
