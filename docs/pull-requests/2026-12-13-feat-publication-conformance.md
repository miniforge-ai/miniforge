<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(artifact): a conformance fixture for publication storage

## Overview

This PR adds seven checks that every adapter of the `PublicationStorage`
port must pass. The local directory passes the six that its test can run.
API surface class 1: in-process protocols and EDN values.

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
   4. `:check/one-creator-wins`: eight callers store under one id at once.
      One is answered `:created`, and its record is the one stored. Callers
      that do not answer within a minute are stopped, and the check fails.
   5. `:check/records-survive-a-restart`: a storage opened after the record
      was stored has it, and so does one that had looked for it before.
      Neither lets it be replaced.
   6. `:check/cut-off-storage-is-an-anomaly`: a storage that cannot reach
      its records never says that one is absent or that there are none.
   7. `:check/write-refused-to-others`: another identity can neither replace
      a record nor store one.
2. `interface.cljc`: `run-publication-conformance` and
   `publication-write-refused`.
3. `conformance`: `at-once` calls functions together, one thread each, and
   interrupts those that take too long. Any fixture that races callers can
   use it.
4. The hosting-target contract describes the fixture.

### Decisions

1. The last three checks need a hook from the adapter's owner: how to reopen
   the storage, cut it off, and write as another identity. A check without
   its hook is unrun, never passed.
2. The in-memory fake has nothing to reopen or cut off, so on its own it
   leaves those three unrun and qualifies no target.
3. A cut-off storage may answer with any anomaly. The port does not say
   which.
4. The checks do not cover a stored record whose id cannot be named. Only an
   adapter's own tests can make one.

## Testing Plan

1. The directory adapter passes six checks over a real directory. The seventh
   needs a second identity, which the test does not have, so it is unrun.
   That test forces a 16 MiB record to disk, so it is an integration test, in
   `projects/miniforge`.
2. 38 broken storages each fail the checks that cover their fault, and no
   others. `publication_conformance_test.clj` lists them.
3. No result quotes a record.
4. `at-once` is tested with callers that each wait for the others, and with
   one that never returns.
5. 50 deliberate changes to the fixture, one at a time, were each caught by a
   test. One other was not: without the latch that lets the callers go
   together, the race only becomes less likely.

## Deployment Plan

Merge to main. Nothing calls the fixture outside tests.

## Related Issues/PRs

1. #2734: the issue this is part of. #2748: the contract.
2. #2952: the shared runner. #3027: the port.

## Follow-ups

A fixture for the mutable `ArtifactStore`, once its promises are written
down.

## Checklist

- [x] Added or updated tests.
- [x] Updated the contract.
- [x] No default behavior changes.
