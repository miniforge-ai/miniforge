<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(ledger-store): file and journal ledgers never read a write they did not acknowledge

## Overview

A write to the file or journal ledger can fail after its record is already in place. The rename or link
succeeds, then forcing the file or its directory to stable storage fails. The writer returns
`ledger-unavailable`, but the record stayed in place, and reads took no lock. A read could then return a
write that was never acknowledged. That breaks the `LedgerStore` protocol's second guarantee: a read returns
the latest acknowledged write.

This PR makes both stores undo such a write before they release the key's lock. Every read now holds that
lock, so no reader sees a write between its placement and its undo. If the undo fails too, the store refuses
that key until it is reopened, rather than serving either version.

## Motivation

The audit sink's directory adapter (#2799) settles an append by reading its claim back from a ledger
checkpoint. With the file ledger, a claim whose write failed after the rename read back as if it had
landed. Copilot traced this on #2799. Each caller could work around it, but the protocol already promises
the property, so the fix belongs in the stores. The job store (#2808, #2814) uses the same stores.

## Layer

Infrastructure: `ledger-store`, plus one docstring in `agent-environment`. Base branch: `main`.

## Changes in Detail

1. `disk.clj`:
   1. `publish!` takes the record it replaces. When the write fails once the move has been tried
      (`moved-noting!`), `publish!` writes that record back, or removes the file when the key had no record.
      A write that fails earlier, as on a full disk, changed nothing, so nothing is undone.
   2. `refusal-after-undo`: the write's refusal, with the undo's anomaly data as `:ledger/undo` when the undo
      failed too.
   3. `withdrawn!`: removes a file that was not acknowledged, then forces its directory.
   4. `publish-new!`, which only the journal calls, notes when its link holds (`linked-noting!`). A publish
      that fails after that removes the file again; one that fails before it removes nothing. The decision
      never asks the filesystem, because `File.exists` also returns false when the lookup itself fails.
   5. `with-record-lock`: `with-lock` for the key a record file belongs to, for listings that start from
      files.
   6. The `with-lock` docstring says readers hold the lock too.
   7. `settled` and `settled-listing`: each open store keeps the set of keys whose undo failed. Reads,
      writes and listings refuse such a key with `ledger-unavailable` and detail `:ledger/undo-failed`.
      `settled` checks and notes the key while the caller holds the key's lock. A caller queued behind the
      failing write is therefore refused, not served the write. `settled-listing` checks after the listing,
      since a key's write can fail while the listing waits for its lock.
2. `file.clj`:
   1. `read-entry` and `entries` read each record under its key's lock. A listing drops a record that
      is gone by the time it holds the lock, as when a first write was undone.
   2. `written` passes the stored record to `publish!`.
   3. `FileLedger` gains an `unsettled-keys` field, the set the `disk.clj` helpers use.
   4. The job service's readiness probe (#2876) writes to the file ledger on a schedule. Undoing only after
      the move matters there. On a full disk the undo would fail as well, and the store would refuse the
      probe's key, and every listing, until reopened.
3. `journal.clj`:
   1. `read-entry`, `entries` and `history` read and verify each chain under its key's lock.
   2. `history` now verifies inside the lock. The chain listing reads later records lazily, so verifying
      outside the lock would read them unlocked.
   3. A failed append is undone by `disk/publish-new!` (item 1.4). A file that existed before the write is
      never removed, since the link to it fails.
   4. The `seen` cache still changes only on a successful write.
   5. The store keeps an `unsettled-keys` set, as the file ledger does.
   6. `entries` drops a key whose chain has no record once it holds the lock, as when a first append was
      undone.
4. `history_transfer.clj`: `export!` reads each chain under its key's lock, then drops a chain with no
   record (`recorded`). Restore refuses an empty chain, so the export would not restore.
5. `interface.clj` in `ledger-store`, and `agent-environment`'s copy of the `file-ledger` docstring, say
   reads hold the key's lock.
6. Test `fixtures.clj`: `placed-then-failing`, `failing-placements` and `pausing` simulate a write that
   fails after placing its file, and `latch-timeout-ms` moved here from `journal_ledger_test`. `arriving`
   and `arrived?` count callers as they reach a key's lock. A test releases a paused write only once its
   callers are queued, with no fixed wait.

## Behavior Changes

1. A read needs write access to the store directory, because it opens and locks the key's lock file.
   A read-only copy of a store can no longer be read through these stores. No caller in this repo reads
   one.
2. Reading a key that was never written creates the store directory and that key's lock file. The journal's
   `chain-keys` already accepts lock files, and the file ledger lists only `.edn` files.
3. A read of a key waits while another thread or process writes that key.
4. A failed write now also republishes or deletes, then forces the directory.

## Limits

1. If the undo fails as well, the store that saw it refuses the key until it is reopened. A store opened
   later, in this process or another, reads whatever the disk holds, as after a crash. `ledger-history` reads
   the disk directly too.
2. The file ledger notes the move before trying it, since a move that throws may still have replaced the
   record. A move that changed nothing therefore also runs the undo, which writes the stored record again.
   The journal removes a file only when its own link succeeded.
3. A writer that crashes between placing its record and forcing it may leave the record visible after a
   restart. No caller received an acknowledgement, so the write's outcome was unknown either way.
4. Journal `entries` and history export find keys by reading each chain's first record, without the lock.
   If a key's first append is undone between listing its directory and reading that record, the listing is
   refused as `ledger-unavailable` with detail `:ledger/missing-file`. Retrying succeeds. The file ledger reads a
   vanished record as absent and
   drops it.

## Testing Plan

### New tests

1. `file_ledger_test`:
   1. `test-a-replaced-record-not-forced-is-undone`: the earlier record is read at its revision.
      `test-a-first-record-not-forced-is-undone`: the key reads as absent and is not listed.
      `test-an-undo-not-forced-either-is-named`: the refusal carries `:ledger/undo`.
   2. `test-a-move-that-throws-after-replacing-the-record-is-undone`: the earlier record is read.
   3. `test-a-probe-answers-again-once-files-can-be-written`: a probe is refused while no file can be
      written. The same open store then answers the probe and lists its keys.
   4. `test-a-read-waits-for-a-write-to-finish-or-undo`: a write pauses after placing its record. A read
      and a listing do not return while it is paused, and afterwards they return the earlier record.
2. `journal_ledger_test`:
   1. `test-a-record-linked-but-not-forced-is-removed`: the new chain file is gone, the head is unchanged,
      and the next write appends at that revision. `test-a-removal-not-forced-either-is-named`: a removal
      that cannot be forced is named in `:ledger/undo`.
   2. `test-a-read-waits-for-a-write-to-finish-or-undo`: the same pause for `read-entry`,
      `ledger-history`, `entries` and `export-ledger-history!`.
   3. `test-a-failed-write-never-removes-a-record-it-did-not-place`: a listing that misses the newest
      record makes a write target a file that exists. The write is refused and the file stays.
   4. `test-a-reader-paused-across-a-write-never-rolls-the-store-back` now also checks that the write
      waits for the paused reader. Before, the write ran while the reader was paused.
   5. `test-an-export-never-holds-a-first-append-that-failed`: an export waits behind a key's first append,
      which fails. The export holds no chain, and it restores.
3. `interface_test`, across the file and journal stores:
   1. `test-a-durable-store-never-reads-a-write-that-failed`: after a write fails once placed, the same
      store and a reopened one read the earlier entry.
   2. `test-a-durable-store-whose-undo-failed-refuses-the-key-until-reopened`: when the undo fails too,
      reads, writes and listings return `:ledger/undo-failed`, and a reopened store reads the earlier entry.
   3. `test-a-durable-store-answers-again-after-writes-that-placed-nothing`: a write that placed nothing is
      refused with no `:ledger/undo`. The same open store then lists and writes.
   4. `test-a-durable-store-refuses-callers-queued-behind-a-failed-undo`: a read, a write and a listing
      wait behind a write whose undo fails. Each returns `:ledger/undo-failed`.
   5. `test-a-durable-store-never-lists-a-first-write-that-failed`: a listing waits behind a key's first
      write, which fails. The listing is empty.

Each failure is simulated by replacing `durability/publish-bytes!` with one that places and forces the
file, then reports a forcing failure. No test waits a fixed time. A test that queues callers behind a
paused write releases it once `arrived?` reports every caller at the key's lock.
`test-a-write-no-reader-would-accept-writes-nothing` also checks
that a journal write refused before anything is written carries no `:ledger/undo`.

### Results

One JVM run of three groups: 122 tests, 700 assertions, 0 failures, 0 errors.

1. `ledger-store`'s six test namespaces.
2. `agent-environment`'s six ledger namespaces: `file-ledger-controller`, `journal-ledger-controller`,
   `history-transfer-controller`, `ledger-transfer`, `ledger-seam` and `judge`.
3. `job-store`'s `ledger`, `conformance` and `interface` namespaces.

Timed one by one after a warm-up run, twice, while other builds shared the machine. Each test this PR adds or
changes ran under rule 310's 100 ms limit in at least one run. Three also went over it once, at 107 to 141 ms.
On a quiet machine at f6f019032 they took 33 to 74 ms.

### Mutants

29 mutants of the source, each run against `ledger-store`'s tests. All 29 are caught:

1. Reads without the lock: file `read-entry` and `entries`; journal `read-entry`, `entries` and
   `history`; history export.
2. Undo removed or weakened: no undo, an undo that always removes the file, a failed undo not reported, a
   removal that deletes nothing, a removal that ignores a failed directory force.
3. When `publish!` undoes: also after a write that never reached the move, never noting the move, or noting
   it only once the move returns.
4. `publish-new!` removal: never removing, removing a file it did not link, never noting the link.
5. Unsettled keys: never noted, never refused, a listing that never checks. In each store, a read or write
   that checks before taking the lock and notes after releasing it, and a listing that checks only before it
   starts.
6. Absent rows and empty chains kept: file and journal listings, history export.

## Deployment Plan

None. Record and chain formats are unchanged. Keys already written have lock files, since every write
creates one.

## Related Issues/PRs

1. #2799: the audit sink's directory adapter, whose Copilot review found this.
2. #2808 and #2814: the job store, which uses these stores.
3. #2804: moved the stores into `ledger-store`.
4. #2876: added `WriteProbe` to the file and in-memory ledgers.

## Checklist

- [x] Reads hold the key's lock in both stores and in history export
- [x] A write that fails after placement is undone before the lock is released
- [x] An undo that fails is reported
- [x] Copilot reviews of 41504f9af and f52a419f0 addressed; its review of f6f019032 had no findings
- [ ] Copilot review of the head that merges #2876 addressed
