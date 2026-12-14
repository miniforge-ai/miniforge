<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(audit-sink): a directory adapter for the audit sink

## Overview

This PR adds `directory-entries` to the `audit-sink` interface: an entry
store in a directory on local disk. A `chained-sink` over it and a durable
ledger is the local audit sink that need 5 of the hosting-target contract
describes. It passes `run-conformance`. API surface class 1: in-process
protocols and EDN values.

## Motivation

Issue #2734 asks for a port, a fake, a local adapter and a conformance
fixture for each need. #2774 added the audit sink's port and in-memory
fake, and #2782 added its fixture. This is the third and last PR for the
audit sink. Until now every entry store was in memory, so no audit entry
survived its process.

## Layer

Infrastructure: an adapter over the local filesystem, behind the
`EntryStore` protocol.

## Changes in Detail

1. `directory/files.clj`: entry files, one per entry, named
   `<sequence>.edn`. `directory.clj` is the `EntryStore` over them.
   1. A write puts the text in a temporary file beside the entry, forced
      to stable storage by `file-durability`'s `write-new-text!`. The
      temporary name starts with a dot, holds a random UUID and ends in
      `.tmp`.
   2. It then hard-links that file as the entry. The link fails if the
      entry exists, so an entry is never replaced. A reader sees a whole
      entry or none. The temporary name is removed either way.
   3. `file-durability`'s `confirm!` then forces the entry and its
      directory entries. Only then is the write reported stored.
   4. A write that finds the entry there returns `sequence-taken`, after
      forcing that entry too. It may be another append's entry, linked but
      not yet forced, which this append is about to rely on. The entry is
      looked for first, so finishing one already linked writes no file and
      works on a full disk. The link still refuses an entry that appears
      after that.
   5. A read returns the entry's text, or nil when there is none. Bytes
      that are not UTF-8 read as the chain broken there, with fault
      `:chain/unreadable`. No sink writes such bytes.
   6. Any other read, write or force failure is a new `store-unavailable`
      anomaly. It names the operation and the path.
2. `interface.clj`: `directory-entries [dir]`. `dir` is a non-blank path
   or a File, and the directory is made on the first write. Anything else
   is a new `invalid-directory` anomaly.
3. `deps.edn`: the component now depends on `file-durability`.
4. The hosting-target contract describes the adapter under need 5, and no
   longer calls it planned.
5. `checkpoint/own-receipt`: an append whose entry cannot be stored after
   its claim returns a new `append-pending` anomaly. It carries the
   receipt the record gets and the failure. The `append!` docstring says
   not to append the record again.
6. `checkpoint/claim-outcome`: a claim write that fails, other than by a
   lost race, is read back before the append answers. A new
   `append-unknown` anomaly covers a read-back that cannot tell. Each
   claim now carries a random id, `:audit/claim`, in the checkpoint.

## Design

1. Temporary file and link, not a write straight to the entry's name. A
   crash part-way through a direct write would leave part of an entry
   there. Every later append would find a different text at that number
   and report the chain broken for good. The ledger's journal places its
   record files the same way.
2. The store detects tampering on read; it does not refuse it. Whoever can
   write both the directory and the ledger can rewrite both to agree. The
   contract says so, and this adapter qualifies a local target only.
3. The directory is made with `mkdirs`, as the file ledger makes its own.
   Its permissions come from the process umask.
4. The filesystem must support hard links. On one that does not, every
   write is `store-unavailable`.
5. `append-pending` closes the gap #2774 left to this PR. After the claim,
   the checkpoint names the record pending, and the next append stores it
   first. A caller that retried the record would append it twice. The new
   subtype tells it not to.
   1. A conflict still means another append stored the entry, and gives
      the receipt.
   2. A broken chain stays `chain-broken`. It is a fault, which no caller
      retries, and detection relies on its subtype.
   3. The category is `:unavailable`: the store or ledger could not
      finish. It is not `:conflict`, the case `append!` says to retry.
6. A failed claim write is read back, because a ledger can make the write
   and lose the answer, or make it late, as over a network. A retry would
   then append the record twice. The file and journal ledgers undo a
   failed write (#2818), so there the read-back finds the revision
   unchanged: item 6.1. When the undo fails too, they refuse the key:
   item 6.4.
   1. The checkpoint still holds the claim, its id included, or is still
      at the revision the claim named. The claim is written again, and
      settled once that write succeeds. After it the revision has moved, so
      the first write can no longer land. The entry is never stored ahead
      of a claim a crash could undo, which the next append would report as
      a broken chain. If the write fails again, `append-unknown`.
   2. The entry at its sequence is its text: another append settled it,
      or stored a byte-identical record there. Text alone cannot tell
      which, so the append returns `append-unknown`, not a receipt.
   3. Neither: another append moved the revision, so the claim was not
      written and no longer can be. The append returns the failure, which
      is safe to retry.
   4. The ledger or entry store cannot answer: `append-unknown`, with the
      receipt and the failure. A read does not show a pending claim, so
      the caller cannot check at once. An append that begins after this
      answer and succeeds stores the claim, or moves the revision so it
      cannot land. The entry at the receipt's sequence then has the
      receipt's digest only if the record, or a byte-identical one, is
      stored. An append that was already running may have moved the
      revision before the claim named it, so its success proves nothing.
   5. A lost race is a conflict before anything is written, so it is
      returned without a read-back.
7. Limits:
   1. After `append-unknown`, the digest check cannot tell this record
      from a byte-identical one another caller stored at that sequence.
      Telling them apart needs the claim id inside the entry, which
      changes the entry format #2774 set: a separate change.
   2. An append that finds another's claim pending stores its entry
      without writing the claim again. It relies on `LedgerStore`
      guarantee (2): a read returns only acknowledged writes, which a
      durable store keeps across a restart. The file and journal ledgers
      keep it since #2818. With a ledger that breaks it, a claim lost in a
      crash leaves its stored entry, and the next append reports
      `:chain/unclaimed`.
   3. Writing the claim again on that path was tried and reverted. Each
      write moves the revision, so two appenders settling one claim
      undo each other's receipt writes and never finish; the two-sinks
      test hung. #2818 fixed the cause in `ledger-store` instead.
8. Imports point one way, with no cycle: `interface` → `directory` →
   `directory.files` → `file-durability.interface`, `anomalies` and
   `anomaly.interface`.

## Testing Plan

1. `directory_test.clj` uses a file ledger and fresh temporary
   directories, deleted afterwards.
   1. `run-conformance` passes every check. Each `:open` opens new stores
      over the same directories, as a fresh process would. Each detection
      comes from its own fault: `:chain/unlinked`,
      `:chain/checkpoint-mismatch` and `:chain/missing`. The store detects;
      its hooks never report a refusal.
   2. A second write at a taken number is refused, even while no file can
      be written. So is a write that another append beats to the link. The
      first text stays, and no temporary file is left.
   3. With `confirm!` stubbed to fail, a write is unavailable, though its
      entry stays linked. Writing it again while forcing fails is still
      unavailable. Once forcing works, it is taken.
   4. An absent entry reads as nil. Bytes that are not UTF-8 break the
      chain as unreadable.
   5. An entry path that is a directory makes the read unavailable. An
      entry directory that is a file makes the write unavailable.
   6. nil, a blank path and a number are refused as invalid directories.
   7. Two sinks over one directory and ledger each append five records at
      once, retrying each lost claim. All ten read back once, numbered 1
      to 10, in one chain.
   8. With forcing failing for entry files only, an append returns
      `append-pending`, with its receipt and the store's failure. A fresh
      sink's next append stores it first. Both records read back once.
2. `interface_test.clj` checks `append-pending` through the memory sink.
   One entry store fails its first write; one ledger fails the write after
   the store. Each gives the receipt and the failure, then a next append
   that stores the record once.
3. A failed claim write is read back. Eleven cases, each followed by an
   append that stores its record once. A receipt must name an entry
   readable at once.
   1. Written, then failed: written again and settled.
   2. Written, then failed twice: `append-unknown`.
   3. Not written: written again and settled.
   4. Written, then settled by another append: `append-unknown`.
   5. Not written, another append at its sequence: the failure.
   6. Written, then the ledger unreadable: `append-unknown`.
   7. Not written, its sequence taken, the entry unreadable:
      `append-unknown`.
   8. Not written while another append claimed the same record: the
      failure, since the claim ids differ.
   9. As 8, with that append's entry linked but unconfirmed:
      `append-unknown`, not a receipt.
   10. Not written twice: `append-unknown`, and the record is not stored.
   11. Not written, then landing after the read-back: `append-unknown`.
4. A lost race with an unreadable ledger after it stays a conflict. A
   claim read back whose entry cannot be stored is `append-pending`.
5. `directory_test.clj`: the file ledger places the claim, then forcing
   fails. The ledger undoes the claim, and the append writes it again and
   returns its receipt. It and the next record read back once.
6. Sixteen mutations of `directory/files.clj` and `directory.clj`, all
   caught:
   1. Copying over the entry instead of linking.
   2. A taken entry reported stored, or reported taken without forcing it.
   3. The temporary file left behind, or one temporary name per number.
   4. Bytes that are not UTF-8 decoded with replacement characters.
   5. A missing entry reported unavailable, or an unreadable one missing.
   6. A failed write, or a failed force, reported stored.
   7. No `mkdirs`.
   8. Any value but nil taken as a directory.
   9. No look for the entry first, or one found reported stored or not
      forced. A lost link reported unavailable.
7. The two forcing mutations in item 6 went uncaught until the stubbed
   test in item 1.3 was added.
8. Seven mutations of the `append-pending` change, all caught:
   1. No wrapping, or wrapping a broken chain or a conflict.
   2. The receipt or the failure left out of the data.
   3. The `:conflict` category, or the `store-unavailable` subtype.
9. Seventeen mutations of the read-back, all caught:
   1. The failure returned without a read-back, or a conflict read back.
   2. An unreadable ledger or entry store taken as not written, or not
      written taken as unknown.
   3. A claim still held not settled, settled without `own-receipt`, not
      written again, or settled at the revision before that write.
   4. Its stored text taken as the receipt or as not written, or read
      at the wrong sequence.
   5. No claim id, or the claim written again only when it is still held,
      or only when the revision has not moved.
   6. `append-unknown` with the `:conflict` category, or without its
      receipt.
10. Three of those went uncaught until tests were added: the conflict
    read back and the missing `own-receipt` (item 4), and the stale
    revision (the readable-receipt check in item 3).
11. The conformance tests pass unchanged. The three namespaces run 45
    tests with 163 assertions.
12. Every ordering of two appends at once, checked by a script outside the
    repository. It runs the append code over an in-memory ledger, with no
    fault or one fault at any of the first four writes. A faulted write was
    not made, was made but reported failed, or landed later.
    1. All 397,756 orderings stored each record once, in one chain.
    2. Without item 6.1's second write for an unmoved revision, a claim
       that landed late stored its record twice.
    3. 10,000 random orderings with two faults, and two or three appends at
       once, also stored each record once.

## Deployment Plan

No caller makes a directory sink yet. The store writes only where a caller
points it.

## Related Issues/PRs

1. Part of #2734.
2. Builds on #2774 (merged), the port and the in-memory fake, and on
   #2782 (merged), the conformance fixture.
3. #2818 (merged): the ledgers undo a write they could not force. This
   PR's review found the gap.

## Checklist

- [x] Directory entry store, each entry linked into place whole
- [x] Passes `run-conformance` over a file ledger
- [x] A test for each failure path
- [x] Contract updated
