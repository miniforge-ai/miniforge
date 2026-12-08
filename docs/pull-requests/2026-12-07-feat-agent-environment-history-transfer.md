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
8. Seven mutants each fail at least one test: no gap check, no misplaced check, no longer-chain
   conflict, no stop on a refused write, no digest check, no chain check on export, and digests
   over lossy UTF-8.
9. Component suite: 182 tests, 0 failures.

## Deployment Plan

Nothing deploys. New functions only.

## Related Issues/PRs

Issue #2506 (agency rows); parent tracker issue #2439. Follows PR #2632 and PR #2635.

## Checklist

- [x] History export and replaying restore, with tests and mutants
- [ ] CI green, Copilot threads resolved, squash-merged
