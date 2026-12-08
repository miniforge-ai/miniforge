<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: Export and restore the journal ledger's history

## Overview

For issue #2506, the last open agency row: after restart, export and restore, ordered replay must
reconstruct the same ownership and expose missing or conflicting records. The ledger export carries
current entries only. This adds a history export for the journal ledger (PR #2632) and a restore
that replays each chain.

## Layer

Infrastructure: a new `ledger.history-transfer` namespace in the `agent-environment` component,
with `export-ledger-history!` and `restore-ledger-history!` on its interface.

Base branch: `main`.

## Changes in Detail

1. `export-ledger-history! [dir file]` verifies every chain in the journal under `dir` and writes
   each one's records as their stored text, oldest first, chains in key-name order, with a SHA-256
   over all the texts. A chain that does not verify is refused and no file is written.
2. `restore-ledger-history! [dir file]` reads the export and, before writing anything:
   1. Reads each record text as a chain record and links it to the one before it, as the journal
      does. Text that is not a chain record is `:history/invalid-record`; a revision absent from
      the run is `:history/missing-record`; a record not linked to its predecessor, or under
      another key, is `:history/broken-chain`; an entry filed under a key its request or lease
      does not name is `:ledger-export/misplaced-entry`. Each names the key and revision.
   2. Checks the digest and that no key has two chains.
   3. Reads and verifies the chain `dir` holds for each key. A record that differs from the
      export's at its revision, or a chain longer than the export's, is a
      `ledger-restore-conflict` listing each key and revision under `:ledger-history/conflicts`.
3. It then appends, under each key's lock, the records `dir` lacks as the same bytes, create-only.
   Each chain's digests and links are kept, so the restored journal exports the same digest.
   A refused write returns the anomaly with the keys written so far; running the restore again
   finishes the job.
4. Support in existing namespaces: `disk/read-digested` also returns the record's text,
   `disk/publish-text-new!` publishes text create-only, and `codec/utf8-bytes`,
   `chain/first-gap`, `transfer/invalid`, `transfer/misplaced?` and `transfer/read-export` are
   public.

## Design Notes

Restoring the stored text, not a re-encoded record, keeps every digest: EDN printing is not stable
for every value (a sorted set reads back as a hash set that prints in another order), and each
record's successor names the digest of its exact bytes.

Restoring an export onto the live journal checks it. PR #2632's first limit was that a key's newest
record, rewritten or deleted, needs an anchor outside the directory. An export is one: a rewritten
newest record is reported as a conflict at its revision, and a deleted one is written back.

Export copies entries as the journal holds them. Restore refuses a misplaced entry, as
`restore-ledger!` does, so an export of a journal holding one does not restore.

## Review Findings

Copilot's first review found three issues, each reproduced by a test that fails without its fix:

1. A restore that linked a record and then failed to sync its directory left the record visible.
   The rerun found it matching and reported the key restored without confirming it, so a sync
   that kept failing still ended in success. Under each key's lock, restore now forces every
   record the destination already holds, and its directory ancestry, before it reports the key
   (`disk/confirm-file!`).
2. A correctly digested export whose key cannot name a directory, such as one holding
   `Instant/MAX`, made restore throw while reading the destination. Such a chain is refused as
   `:history/broken-chain` at revision 1, as the journal refuses one on disk.
3. Restore checked only the exported keys' directories, so a destination holding a stray file
   took the chains and reported success, and the journal then refused the whole directory.
   Restore now checks the destination's layout as the journal does (`chain-files/chain-keys`)
   before any write.

Its second review found three more, each also reproduced by a test that fails without its fix:

1. Two unequal keys the content hash names alike, such as a Date and an Instant for one moment,
   share one directory. Restore wrote the first chain and failed on the second, and no rerun could
   finish. The duplicate check now compares directory names, not keys.
2. The comparison with the destination ran before the key's lock was taken, so a record a writer
   appended in between was missed and the key reported unchanged. Under the lock, restore now
   plans the chain again against what the destination holds then, and reports a conflict.
3. The layout check reads only each chain's first record, so a destination chain the export does
   not hold could have a missing record and still let restore succeed. Restore now verifies every
   chain the destination holds before any write.

Its third review found two more, from keys that are equal but name different directories, such
as `[1 :run :task]` and `[1N :run :task]`; each is reproduced by a test that fails without its fix:

1. Two chains with such keys passed the duplicate check by name, and the journal's listing then
   showed one history. Duplicates are now checked by key and by directory name.
2. A chain filed under one such key whose records name the other passed replay, since the keys
   are equal, and was written under a directory the journal then refuses as misplaced. The
   chain's key must now name the same directory as its first record's, or the chain is refused as
   `:history/misplaced-chain` at revision 1.

Its fourth review found the same gap across the export and the destination: a destination holding
`[1N :run :task]` took an exported `[1 :run :task]` chain in a second directory, and the journal
then listed one of them. An exported key equal to one the destination holds under another
directory name is now a `ledger-restore-conflict` at revision 1, before any write, with a test on
a populated destination that fails without the check.

Its fifth review found that check quadratic: each exported key scanned every held key, so a
10,000-key restore compared keys 100 million times. The held keys are now indexed once by key,
equal keys sharing an entry with the directory names seen, and each exported key is one lookup.

Its sixth review asked that a writer creating `[1N :run :task]` between that check and the lock
on an exported `[1 :run :task]` be excluded, since the two keys lock different files. Not changed
in code. Controller keys are tenant, run and task UUIDs (`schema/Request`), and equal UUIDs name
one directory, so only a raw store caller writing other keys can create such an alias, and two such
callers race the same way with no restore running. Restore's docstring now says to stop every
writer to the destination first, as export's does. Closing the race for raw callers needs a lock
every journal writer takes across keys, a change to the journal's lock layout.

## Not in This PR

1. Guest paths cannot reach the ledger directory, and the store's API only appends; both were
   shown in PR #2632 and earlier rows. This PR adds no new guest-path test.
2. Retention, and choosing the journal store by default.
3. A digest the exporter signs. As for the ledger export, the digest finds damage or edits, not a
   forger who recomputes it.

## Testing Plan

1. Two keys of three revisions export, restore into an empty directory with the same verified
   histories, export again with the same digest, and restore again as unchanged.
2. A controller over a restored journal runs the lease for its tenant, refuses the other tenant,
   and reacquires without a second provision.
3. A destination holding the first export gets only the later records of a second; a live journal
   whose newest record was deleted gets it back.
4. Conflicts: another entry at revision 1 (nothing written for either key), a destination longer
   than the export, and a live journal's newest record rewritten.
5. Nine edited exports are refused with the expected detail, key and revision, and write nothing:
   a dropped record, a changed record, a changed newest record, unreadable text, text that is not a
   record, a chain under another key, a doubled chain, a later format, no digest. So are an escaped
   unpaired surrogate and a missing file.
6. A misplaced entry exports and does not restore; a chain with a deleted record does not export.
7. A restore whose second key's lock cannot be taken reports the first key written, and the rerun
   finishes with the same histories as the source.
8. A restore whose publish links a record and then reports it unconfirmed is refused; its rerun
   with the sync still failing is refused too; the rerun after that confirms the record and
   finishes. A key holding `Instant/MAX` and a destination with a stray file are refused, the
   latter before any write. So are two keys naming one directory, a record appended between
   planning and the lock (a conflict), a destination chain missing a record (before any write),
   two chains for equal keys, and a chain filed under a key its records name apart.
9. Sixteen mutants each fail at least one test: no gap check, no misplaced check, no longer-chain
   conflict, no stop on a refused write, no digest check, no chain check on export, digests over
   lossy UTF-8, no confirmation of held records, no key-name check, no destination layout check,
   duplicates checked by key only, then by name only, no second plan under the lock, no check of
   the destination's other chains, no check of the first record's directory name, and no check of
   equal keys the destination names apart.
10. Component suite: 188 tests, 0 failures.

## Deployment Plan

Nothing deploys. New functions only.

## Related Issues/PRs

Issue #2506 (agency rows); parent tracker issue #2439. Follows PR #2632 and PR #2635.

## Checklist

- [x] History export and replaying restore, with tests and mutants
- [ ] CI green, Copilot threads resolved, squash-merged
