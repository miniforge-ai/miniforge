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
      not yet forced, which this append is about to rely on.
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
6. Imports point one way, with no cycle: `interface` → `directory` →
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
   2. A second write at a taken number is refused. The first text stays,
      and no temporary file is left.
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
3. Twelve mutations of `directory/files.clj` and `directory.clj`, all
   caught:
   1. Copying over the entry instead of linking.
   2. A taken entry reported stored, or reported taken without forcing it.
   3. The temporary file left behind, or one temporary name per number.
   4. Bytes that are not UTF-8 decoded with replacement characters.
   5. A missing entry reported unavailable, or an unreadable one missing.
   6. A failed write, or a failed force, reported stored.
   7. No `mkdirs`.
   8. Any value but nil taken as a directory.
4. The two forcing mutations in item 3 went uncaught until the stubbed
   test in item 1.3 was added.
5. Seven mutations of the `append-pending` change, all caught:
   1. No wrapping, or wrapping a broken chain or a conflict.
   2. The receipt or the failure left out of the data.
   3. The `:conflict` category, or the `store-unavailable` subtype.
6. The conformance tests pass unchanged. The three namespaces run 41
   tests with 118 assertions.

## Deployment Plan

No caller makes a directory sink yet. The store writes only where a caller
points it.

## Related Issues/PRs

1. Part of #2734.
2. Builds on #2774 (merged), the port and the in-memory fake, and on
   #2782 (merged), the conformance fixture.

## Checklist

- [x] Directory entry store, each entry linked into place whole
- [x] Passes `run-conformance` over a file ledger
- [x] A test for each failure path
- [x] Contract updated
