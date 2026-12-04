<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: Keep every ledger revision in a hash-chained journal

## Overview

For issue #2506. `journal-ledger` is a durable ledger store that keeps every revision. Each key's
entries form a chain of record files, one per revision, each naming the hash of the one before. A
write appends the key's next record and never replaces one. `ledger-history` returns a key's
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

1. `ledger.chain`, pure: a record holds the key, revision, entry and the previous record's hash,
   and its own hash covers all of them. `extended` verifies the records after a known head: each
   must be at the next revision, link to the previous hash, match its own hash and have the record
   shape. A gap is `:history/missing-record`; anything else is `:history/broken-chain`.
2. `ledger.chain-files`: a directory per key, one file per revision, named by the zero-padded
   revision.
3. `ledger.journal`, the store. A write, under the key's lock, verifies the chain head, checks the
   revision the caller read, and publishes the next record create-only. A read verifies only the
   records it has not read before; the store keeps each key's verified head. A chain that shrinks
   below a head the store read is refused.
4. `disk/publish-new!`: publication by hard link, which fails when the target exists, so a record
   file is never replaced, even by a writer outside the lock.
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

The file ledger stays, one compact file per key, for callers that do not need history.

Limits:

1. The chain proves every record that has a successor. A key's newest record, rewritten and
   resealed or deleted, is caught by a store that already read it; otherwise it needs an anchor
   outside the directory, such as an export digest.
2. Anyone who can write the directory can still delete a whole key's chain. The store's own API
   never rewrites or deletes a record.
3. Every decision is a file, including two per exec call (admission and clear). Retention is not
   in this PR.
4. A store verifies each record once. `ledger-history` verifies the whole chain again.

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
      entry changed under its old hash; changed and resealed; the last record resealed with a
      changed entry shape, key, revision or field; a record that is not one EDN value; a deleted
      middle record; a last record deleted after a store read it; a stray file; a chain copied
      under another key.
   6. `publish-new!` refuses to replace an existing record file.
   7. An entry that would not read back is refused with nothing written.
   8. A controller over the journal acquires, runs one exec, and releases. The history runs from
      `provisioning` to `released` with contiguous revisions and holds the exec's admission; a
      fresh controller over the same directory reads the lease as released.
2. Mutation check: with each of the 16 new checks removed or inverted in turn, at least one test
   fails.
3. The agent-environment suite passes: 166 tests with 637 assertions. clj-kondo and stratum-lint
   are clean.

Fake-provider evidence only.

## Deployment Plan

Nothing deploys. The component is opt-in, and the caller chooses the store.

## Related Issues/PRs

Issue #2506 (agency rows: decision history); parent tracker issue #2439.

## Checklist

- [x] Journal store, chain rules, create-only publication, tests and a mutation check
- [ ] CI green, Copilot threads resolved, squash-merged
