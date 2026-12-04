<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: Export and restore the agent-environment lease ledger

## Overview

For issue #2506. A lease ledger can now be moved to a fresh service. `export-ledger!` writes every
entry in a ledger store to one EDN file with a digest of its records. `restore-ledger!` writes that
file into another store and overwrites nothing. A controller over the restored store serves the
same leases, to the same tenants, with the same generations, claims, request digests and cleanup
intents.

API surface class 1: in-process EDN. Only this component's restore reads an export file; it is
not a customer import format.

## Layer

Infrastructure (the export file's codec and durable write) and application (export and restore
over the `LedgerStore` port).

Base branch: `main`. Depends on nothing open.

## Motivation

Issue #2506 asks that the ledger can be exported and restored into a fresh service process,
preserving effect identities and tenant access. Until now the ledger lived in one store with no
way out. A service could not be rebuilt or moved without losing every lease and every pending cleanup.

## Changes in Detail

1. `ledger.codec`, new: the EDN codec that `ledger.disk` had inline, moved so record files and
   exports share it. It writes Instants under `#mf/instant` and reads them back as Instants.
   `read-values` returns up to the first two values in a text, so a caller can tell one value
   from trailing content.
2. `ledger.disk`:
   1. Decodes records through `codec`. The trailing-content check is unchanged.
   2. `write-document!`: writes one value as a file, forced to stable storage. A value that does
      not read back as written is refused before anything is written.
   3. `read-document`: the one EDN value a file holds, or the anomaly for a missing file, bad
      text, or trailing content.
3. `ledger.transfer`, new:
   1. `export!`: lists the store and writes the export. Entries are sorted by a hash of their
      key's ids as strings. Ties break on the printed key, which keeps types (a UUID and its string tie on the first).
      One ledger always exports the same bytes. Keys without an entry are
      left out. Store revisions are not exported; the target assigns its own. A `Date` subclass
      other than `java.sql.Timestamp`, such as a `java.sql.Date` request expiry, is exported as
      the equal `java.util.Date` of the same millisecond. An entry that restore would refuse as
      misplaced, or with no canonical form to digest, is refused as `ledger-unavailable`.
      The detail is `misplaced-entry` or `no-canonical-form`, and no file is written.
   2. `restore!`: reads and checks the export, reads every key in the target, and only then
      writes. It refuses an export it cannot trust as `ledger-export-invalid`, with one of these
      details:
      1. `unreadable`: the file is missing or does not hold exactly one EDN value.
      2. `unsupported-format`: checked before the shape, so a later format with more keys is
         never reported as malformed.
      3. `malformed`: the shape is wrong.
      4. `digest-mismatch`: a record changed after export.
      5. `no-canonical-form`: a record holds a Date and an Instant for one moment in one set or
         map, which the content hash refuses rather than collapse.
      6. `misplaced-entry`: an entry stored under a key that its request or its lease does not
         name, such as another tenant's.
      7. `duplicate-key`.
   3. A key the target holds with another entry refuses the whole restore as
      `ledger-restore-conflict`, before any write. A key already holding the same entry is written
      again. A write that failed after its record became visible may not be durable.
      Restore reports a key only once the store acknowledged it in that restore.
   4. Each write is a compare-and-set against the revision read during planning. A write the
      store refuses stops the restore with the store's anomaly, carrying the keys written and
      rewritten so far. Restoring the same export again finishes the job.
4. `interface`: `export-ledger!` and `restore-ledger!`, validated at the boundary.
   `validation/LedgerDir` is renamed `LocalPath`, since it now also checks export file paths.
   `validation/LedgerStore` is new.
5. `ledger/store-failure` is public, so `transfer` normalizes store anomalies the same way the
   ledger does.
6. Two refusal reasons with system messages: `ledger-export-invalid` (`:invalid-input`) and
   `ledger-restore-conflict` (`:conflict`).

Import graph (arrows point down; no cycles):

```text
interface ─► ledger.transfer ─► ledger, ledger.disk, lease, ledger.printing
                                   ledger.disk ─► ledger.codec ─► ledger.printing
```

## Review Findings

Copilot's first review raised two findings. Both reproduced: the new tests fail, or throw, against
the first version.

1. A file-store write can rename its record into place and then fail to sync the directory. A
   retried restore then found the entry equal and reported it restored without the store ever
   acknowledging it. Fixed: an equal entry is written again, and the restore reports it only
   once that write is acknowledged.
2. A Date and an Instant for one moment in one set make the content hash throw.
   Export and restore therefore threw instead of returning an anomaly. Fixed: the digest's refusal is caught at one
   place and returned as data, and keys sort by their ids as strings, which cannot throw.

Copilot's second review raised one more: a request may expire at a `java.sql.Date`.
The request schema accepts it and the ledger keeps it, but its `toInstant` throws. Exporting such a ledger therefore threw.
Reproduced, then fixed: export writes any `Date` subclass but `Timestamp` as the
equal `java.util.Date`, so the ledger exports and restores. The conversion names no
`java.sql.Time`, a class Babashka lacks, so the component still loads there.

A third review raised two more, both fixed:

1. A UUID key and the same key as strings sorted alike, so their order, and the export's bytes
   and digest, followed the store's listing. Ties now break on the printed key.
2. Export wrote entries restore always refuses, such as one whose request does not name its key.
   Export now applies restore's misplaced-entry check and refuses before writing.

## Design Notes

The easy option was to copy a file ledger's directory. It is rejected for three reasons:

1. A copy cut short looks complete.
2. Nothing checks that an entry sits under its own tenant's key.
3. It only works for the file store.

The export carries a digest and is checked record by record, and it works for any `LedgerStore`.

The digest detects a damaged or edited export. It does not authenticate one: anyone who can edit
the file can recompute it. An export needs the same protection as the ledger directory.

Stop every controller using the source store before exporting. An entry written after the export
is not in it, and two services restored from one ledger would each believe they own its leases.

Keep an export file out of every file ledger's directory. That store reads each `.edn` file there
as one of its records.

## Not in This PR

1. Artifact references. `persist-artifacts!` returns the artifact store's references to the
   caller. The ledger does not record them, so an export cannot carry them. The issue's row asks
   for accepted artifact and checkpoint references too, so it stays open until the ledger records
   them.
2. A cross-process test. Here the restored store is read by a new controller in the same JVM. The
   file ledger's cross-process test under `bb test:integration` already shows a new process reads
   what that store acknowledged.

## Testing Plan

1. `ledger_transfer_test`:
   1. A ledger exported from a file store and restored into a fresh one holds equal entries. A
      fresh controller over it runs the lease for its tenant and refuses tenant B.
      A replayed acquire returns the same environment without a second `provision!` call. A second export
      has the same digest.
   2. A provision the ledger missed before export is adopted by the restored service after its
      claim expires, with one `provision!` call in all.
   3. One export restored twice reports every key unchanged the second time. A store holding
      another entry for one key refuses the restore and keeps only its own entry.
   4. Each untrusted export writes nothing. Cases include edited records, records with no canonical form, and entries
     moved to tenant B's key.
      The moved-entry cases keep either the lease or request naming tenant A.
      Other cases cover duplicated records, later formats with extra keys, dropped digests, missing files and trailing content.
   5. Export refuses entries that restore would reject as misplaced or that have no canonical form. It writes no file.
      It also refuses values that would not read back as written, such as a `java.sql.Timestamp`.
      A `java.sql.Time` and a `Date` subclass whose `toInstant` throws
      export as plain dates. Two stores holding a UUID key and its string key, written in
      opposite orders, export the same digest.
   6. A ledger whose request expires at a `java.sql.Date` exports and restores.
      A fresh controller over the restored store returns the same environment for the request.
   7. A restore whose writes land but go unacknowledged reports the store's refusal each time.
      Once the store acknowledges again, the entry is written once more and reported.
   8. A key with no entry is not exported.
   9. A restore the store interrupts after one write names that key, and a second restore writes
      the rest.
2. Mutation check: remove each of the 19 `transfer` checks and 3 `disk` checks in turn. At least one test fails for each.
   The `disk` checks cover record trailing content, one document value, and lossless write.
3. The agent-environment suite passes: 124 tests with 477 assertions. clj-kondo, stratum-lint
   and `bb lint:malli-types:check` are clean.

Fake-provider evidence only. Receipts stay `:profile/unqualified`.

## Deployment Plan

Nothing deploys. The component is opt-in.

## Related Issues/PRs

Issue #2506; parent tracker issue #2439.

## Checklist

- [x] Export and restore with checks, tests and a mutation check
- [ ] CI green, Copilot threads resolved, squash-merged
