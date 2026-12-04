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
way out, so a service could not be rebuilt or moved without losing every lease and every pending
cleanup.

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
   1. `export!`: lists the store and writes the export. Entries are sorted by their key's content
      hash, so one ledger always exports the same bytes. Keys without an entry are left out.
      Store revisions are not exported; the target assigns its own.
   2. `restore!`: reads and checks the export, reads every key in the target, and only then
      writes. It refuses an export it cannot trust as `ledger-export-invalid`, with one of these
      details:
      1. `unreadable`: the file is missing or does not hold exactly one EDN value.
      2. `unsupported-format`: checked before the shape, so a later format with more keys is
         never reported as malformed.
      3. `malformed`: the shape is wrong.
      4. `digest-mismatch`: a record changed after export.
      5. `misplaced-entry`: an entry stored under a key that its request or its lease does not
         name, such as another tenant's.
      6. `duplicate-key`.
   3. A key the target holds with another entry refuses the whole restore as
      `ledger-restore-conflict`, before any write. A key holding the same entry is left as it is.
   4. Each write is a compare-and-set against the revision read during planning. A write the
      store refuses stops the restore with the store's anomaly, naming the keys already written.
      Restoring the same export again finishes the job.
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
   caller; the ledger does not record them, so an export cannot carry them. The issue's row asks
   for accepted artifact and checkpoint references too, so it stays open until the ledger records
   them.
2. A cross-process test. Here the restored store is read by a new controller in the same JVM. The
   file ledger's cross-process test under `bb test:integration` already shows a new process reads
   what that store acknowledged.

## Testing Plan

1. `ledger_transfer_test`:
   1. A ledger exported from a file store and restored into a fresh one holds equal entries. A
      fresh controller over it runs the lease for its tenant, refuses tenant B, and returns the
      same environment for a replayed acquire with no second `provision!` call. A second export
      has the same digest.
   2. A provision the ledger missed before export is adopted by the restored service after its
      claim expires, with one `provision!` call in all.
   3. One export restored twice writes nothing the second time. A store holding another entry
      for one key refuses the restore and keeps only its own entry.
   4. Each untrusted export writes nothing: an edited record, an entry moved to tenant B's key
      (once with its lease still naming tenant A, once with its request still naming tenant A), a
      duplicated record, a later format with an extra key, a dropped digest, a missing file, and
      trailing content.
   5. An entry that would not read back as written, such as a `java.sql.Timestamp`, is not
      exported, and no file is left.
   6. A key with no entry is not exported.
   7. A restore the store interrupts after one write names that key, and a second restore writes
      the rest.
2. Mutation check: with each of the 11 checks in `transfer` and 3 in `disk` (record trailing
   content, one document value, lossless write) removed in turn, at least one test fails.
3. The agent-environment suite passes: 120 tests with 461 assertions. clj-kondo, stratum-lint
   and `bb lint:malli-types:check` are clean.

Fake-provider evidence only. Receipts stay `:profile/unqualified`.

## Deployment Plan

Nothing deploys. The component is opt-in.

## Related Issues/PRs

Issue #2506; parent tracker issue #2439.

## Checklist

- [x] Export and restore with checks, tests and a mutation check
- [ ] CI green, Copilot threads resolved, squash-merged
