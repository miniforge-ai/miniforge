<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: Keep every ledger revision in a hash-chained journal

## Overview

For issue #2506. `journal-ledger` is a durable ledger store that keeps every revision. Each key's
entries form a chain of record files, one per revision, each naming the SHA-256 of the stored bytes
of the one before. A write appends the key's next record and never replaces one. `ledger-history` returns a key's
revisions with the whole chain verified.

API surface class 1: in-process EDN.

## Layer

Infrastructure: a ledger store behind the existing `LedgerStore` port, and its file mechanics.

Base branch: `main`.

## Motivation

The issue's agency rows ask for decision history kept apart from the mutable ownership projection,
and note that compare-and-set replacement alone is not an append-only audit. The durable file store
is that replacement: each write renames a new record over the key's old one, so an earlier claim,
admission or cleanup intent is gone once the next write lands, and nothing shows it existed.

## Changes in Detail

1. `ledger.chain`, pure: a record holds the key, revision, entry and the digest of the previous
   record's stored bytes. `extended` checks a chain against a known head: every revision from 1 to
   the last is present, the record at the head still has the digest it was verified with, and each
   later record is at the next revision, names the previous digest and has the record shape. A gap
   is `:history/missing-record`; anything else is `:history/broken-chain`. `next-record` refuses an
   entry no reader would accept as `:history/invalid-record`.
2. `ledger.chain-files`: a directory per key, one file per revision, named by the zero-padded
   revision.
3. `ledger.journal`, the store. A write, under the key's lock, verifies the chain head, checks the
   revision the caller read, and publishes the next record create-only. A read checks that every
   earlier revision is still present, reads the record at the head it verified again, and verifies
   only the records written since, reading those by name, since a directory listing need not show
   a file linked while it runs. The store keeps each key's verified head and never lets a reader
   replace it with an older one. A chain that shrinks below a head the store read is refused.
4. `disk/publish-new!`: publication by hard link, which fails when the target exists, so a record
   file is never replaced, even by a writer outside the lock. `disk/read-digested` reads a record
   with the SHA-256 of its bytes.
5. `interface/journal-ledger` and `interface/ledger-history`.

## Design Notes

The rejected option was a history store beside the file ledger, written before or after each
ledger write. Two writes per decision need an order and a recovery for a crash between them:
history first leaves a recorded decision that never applied; ledger first leaves an applied
decision with no record. Making the chain the store removes the second write. The compare-and-set
is the append, since a revision is taken once its file exists, and the current entry is the
chain's last record. The ownership projection is what a read derives, never stored state that can
drift from the history.

With this store as the ledger, the admission a controller writes before dispatch is itself an
appended record, so history that cannot be written means no provider call. The existing admission
tests show that for any ledger failure.

Records link by the SHA-256 of their stored bytes, not by the shared canonical content hash. That
hash collapses some distinct values, such as a set holding 1 and 1.0, and throws on others, such as
`Instant/MAX`. Over the stored bytes, every change counts and digesting cannot fail.

The file ledger stays, one compact file per key, for callers that do not need history.

Limits:

1. The chain proves every record that has a successor. A key's newest record, rewritten or
   deleted, is caught by a store that already read it; otherwise it needs an anchor outside the
   directory, such as an export digest. An earlier record rewritten after a store read it is
   caught by `ledger-history` or a fresh store, not by that store's reads.
2. Anyone who can write the directory can still delete a whole key's chain. The store's own API
   never rewrites or deletes a record.
3. Every decision is a file, including two per exec call (admission and clear). Retention is not
   in this PR.
4. A store verifies each record's links once. `ledger-history` verifies the whole chain again.
5. Durability is shown in one JVM only. A write forces the record's bytes, links the file, forces
   it again and syncs its directory before it returns (`file-durability/publish-bytes!`), and
   writers in other processes serialize on the same file lock the file ledger uses; a writer
   outside the lock still cannot replace a record, since the link fails. No test crashes a writer
   mid-publication or runs a second process, and a filesystem without hard links refuses every
   write as ledger-unavailable.

## Review Findings

Copilot's first review found five gaps, each reproduced with a test before the fix:

1. A first record holding `nil` made `entries` skip the key as if its chain were empty. Only a
   directory with no record files is skipped now.
2. A store that had read a chain missed its tip rewritten and resealed, and an earlier record
   deleted. Each read now checks every revision is present and reads the verified tip again.
3. A reader that verified an older head could overwrite a newer one a writer had cached, hiding a
   later truncation. The cached head only moves forward.
4. An entry that round-trips as EDN but no reader accepts, such as a vector, was published. The
   record is checked against the chain rules before it is written.
5. A set holding a Date and an Instant for one moment made the hash throw on the read path.

Its second review found three more, all from hashing values with the canonical content hash:

1. That hash collapses a set holding 1 and 1.0 to one element, so cutting the set to the surviving
   element kept every hash and link, and even `ledger-history` accepted it.
2. It throws `DateTimeException` for `Instant/MAX`, which the catch for finding 5 above missed.
3. Naming a damaged first record's key, to match it to its directory, threw outside any exception
   boundary.

Records now link by the digest of their stored bytes, which closes the first two and finding 5
above, and a key the content hash cannot name is refused as `:history/broken-chain`.

Its third review found two more. The collision test trimmed a record that did not hold the set;
it now trims the set's own record. A read returned the cached entry object, so mutating a Date
written or returned earlier changed later reads at that revision; a head is now built from the
tip as read again from disk.

Its fourth review asked for a closer look at concurrent appends. A listing taken while a writer
links revisions 4 and 5 may show 5 without 4, and a reader then reported a missing record on a
healthy journal. Revisions past the store's verified head are now read by name up to the highest
listed; the listing decides gaps only below that head, where every file predates it.

Its fifth review found that those reads were eager: a stray file named for a revision far past
the chain made the store read every revision up to it before verification could stop. They are
now lazy, and verification stops at the first gap.

Its seventh review summary named two findings for a human to assess, both real. A write encoded
the record once to publish it and again to digest it, so a Date another thread changed in between
left the cached digest unlike the bytes on disk, and the next append linked to the wrong digest.
`publish-new!` now returns the digest of the bytes it wrote. And `entries` listed only the key
directories on disk, so a key's whole chain deleted after a store read it was dropped from the
listing, and from any export; keys the store has read are now listed too, and such a key is
refused as missing.

Its eighth review summary asked whether a chain the store cannot reach could be skipped, so a
populated ledger would list and export as empty. It could: the listing kept only entries that
stat as directories. The store directory holds chain directories and their lock files only, and
anything else is now refused as `:history/stray-file`.

## Size

The PR is 626 reportable lines, over the 600 budget, with an override in its description. It
opened at 476; the rest is the fixes and regression tests from eight review rounds.

## Not in This PR

1. Exporting and restoring a key's history, and replay checks across an export. The ledger export
   still carries current entries only.
2. Choosing the journal store anywhere by default.
3. Real-provider evidence.

## Testing Plan

1. `journal_ledger_test`:
   1. Each write appends a record; the first record's bytes are unchanged by later writes, and
      each record names the previous one's hash.
   2. A write naming an earlier revision, or none, is a conflict, and the history is unchanged.
   3. A fresh store reads the chain head and lists the key, skipping a key directory with no
      records.
   4. Two stores racing on one key through two spellings of one directory: every acknowledged write
      is in the chain, revisions run 1 to n with no gap, and the only failures are the conflicts
      `ledger/change!` reports after its retries.
   5. Tampering on disk is refused, with the revision and reason where the chain decides it: an
      entry changed, refused at its successor; the last record changed in entry shape, key,
      revision or by an extra field; a set the content hash collapses, cut to either element; a
      record that is not one EDN value; a deleted middle record; a first record holding `nil`, or
      a key the content hash cannot name; a stray file; a chain copied under another key.
   6. A store that already read the chain: the last record rewritten is refused and nothing
      appends to it; the last record made unreadable; an earlier record deleted; the last record
      deleted; the whole chain deleted, which `entries` refuses instead of omitting. An entry in
      the store directory that is not a chain, such as a stray file or a dangling link, is
      refused by `entries` too.
   7. An entry whose Date changes while it is written: the chain stays readable after the next
      append.
   8. A reader paused between listing the chain and keeping its head, across another write, does
      not move the store's head back: a later truncation is still refused.
   9. `publish-new!` refuses to replace an existing record file.
   10. A listing that misses a record linked during it does not read as a gap: the record is read
       by name. A stray name far past the chain is refused at the first gap, within a time bound.
   11. A read returns the entry as stored: mutating a Date written or returned earlier changes
       nothing.
   12. An entry that would not read back, or is not a map, is refused with nothing written.
       Entries the content hash cannot canonicalize or collapses are written and read back as
       written.
   13. A controller over the journal acquires, runs one exec, and releases. The history runs
       from `provisioning` to `released` with contiguous revisions and holds the exec's
       admission; a fresh controller over the same directory reads the lease as released.
2. Mutation check: with each of the 33 new checks removed or inverted in turn, at least one test
   fails.
3. The agent-environment suite passes: 174 tests with 656 assertions. clj-kondo and stratum-lint
   are clean.

Fake-provider evidence only.

## Deployment Plan

Nothing deploys. The component is opt-in, and the caller chooses the store.

## Related Issues/PRs

Issue #2506 (agency rows: decision history); parent tracker issue #2439.

## Checklist

- [x] Journal store, chain rules, create-only publication, tests and a mutation check
- [ ] CI green, Copilot threads resolved, squash-merged
