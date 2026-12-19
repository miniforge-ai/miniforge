<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(artifact): a storage port for published artifacts

## Overview

This PR gives `artifact/publish!` a port, `PublicationStorage`, for where
published artifacts are kept. The local directory becomes its first adapter,
and an in-memory fake joins it. Callers that pass a directory path see no
change. API surface class 1: in-process protocols and EDN values.

## Motivation

Issue #2734 asks for a port wherever miniforge needs something from its
host. Published artifacts are part of need 3, durable state, in the
[hosting-target contract](../architecture/hosting-target-contract.md). Today
the local filesystem is the only place they can go. A host that keeps them
in an object store would have to change miniforge.

## Layer

Application: a port, two adapters, and the existing publication code moved
over the port. No new component and no new dependency.

## Changes in Detail

1. `interface/protocols/publication_storage.clj`: the port.
   1. `create-record!` stores bytes under an id unless something is stored
      there. It answers `:created` or `:exists`, and either one means the
      stored bytes last through a crash.
   2. `read-record` returns the bytes, and nil only when nothing is stored.
   3. `record-ids` lists every id, or is an anomaly. It never leaves out an
      entry it cannot name.
2. `publication_directory.clj`: the local adapter. Its file handling is what
   `publication.clj` did: a forced temporary file, then a hard link that
   cannot replace anything.
3. `publication_memory.clj`: the fake. It copies bytes in and out, since a
   byte array can be changed by whoever holds it.
4. `publication.clj` and `publication_inventory.clj` now use only the port.
   They encode, read back, check the checksum and compare the content. The
   reading half moved to a new `publication_read.clj`, because one file may
   hold three layers at most.
5. `interface.cljc`: `publish!`, `read-published` and `list-published` take
   a directory path or a storage. `directory-publication-storage` and
   `memory-publication-storage` make one.
6. The contract describes the port.

## Design

1. The port stores bytes, not artifacts. Encoding, the checksum and the
   comparison stay in miniforge, so an adapter cannot get them wrong. An
   object store needs only a create-if-absent write, a read and a list.
2. `publish!` trusts no answer on its own. It reads the record back through
   the port, and returns the artifact only when the content matches.
3. The order changed in one case. The directory adapter now forces an
   existing record to disk before its content is compared, not after. A
   refused conflict therefore costs one more force.
4. A create whose temporary file cannot be deleted is still an anomaly that
   names the published artifact, as before. The adapter's anomaly carries
   `:publication/stored`, so `publish!` knows the record is there.
5. Reading does not rely on the adapter either. A record over 16 MiB is not
   parsed, and a listing that is not a vector is a fault, not an empty one.

## Testing Plan

1. `publication_test.clj` passes as it was, apart from a helper moved to
   `publication_fixtures.clj`.
2. `publication_storage_test.clj` runs one sequence over the fake, a path
   and the directory adapter. It also gives `publish!` storage that answers
   wrongly, throws, or loses the record. Listings that are not a vector and
   records over the limit are faults.
3. `publication_directory_test.clj` covers the adapter's own answers:
   created once, unsafe paths, a symlink in a record's place, and a record
   file that names no id.
4. 39 deliberate changes to the code were made one at a time, and 38 were
   caught. The one left is a check that the read itself repeats: opening a
   symlink is refused either way.

## Deployment Plan

Merge to main. Records already published are read as before: their format,
names and location are unchanged. Reverting the PR restores the previous
state.

## Related Issues/PRs

1. #2734: the issue this is part of. #2748: the contract.

## Follow-ups

1. A conformance fixture for the port, on the shared runner from #2952.
2. The `ArtifactStore` fixture, after its promises are written down.

## Checklist

- [x] Tests written with the code
- [x] Contract updated
- [x] No new external dependency
