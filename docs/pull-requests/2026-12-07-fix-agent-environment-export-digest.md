<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: Ledger export digests the bytes of its records

## Overview

For issue #2506. The ledger export's digest was the canonical content hash of its records. That
hash misses some edits, and it throws on some values, which made the export itself throw. The
digest is now the SHA-256 of the records' EDN bytes, the same kind of digest the journal ledger
(PR #2632) links its records by.

## Layer

Infrastructure: `ledger.transfer` in the `agent-environment` component.

Base branch: `main`.

## Motivation

PR #2632 found two faults in the content hash when it chained journal records, and stopped using
it there. The export still used it:

1. It reads a set holding 1 and 1.0 like a set holding only 1.0. An export edited from one to the
   other kept its digest, and restore accepted it.
2. It throws `DateTimeException` for `Instant/MAX`. The export caught only
   `IllegalArgumentException`, so exporting a ledger whose entry held `Instant/MAX` threw instead
   of returning an anomaly.

## Changes in Detail

1. `digest-of` is the SHA-256 of `codec/encode` of the records. It returns nil only for a string
   with no UTF-8 form, which export and restore report as `:ledger/unencodable` and
   `:ledger-export/unencodable`, replacing `:ledger/no-canonical-form` and
   `:ledger-export/no-canonical-form`.
2. Export digests its records as restore will read them back (`as-restored`): printed, then read.
   Printing is not stable across that trip for every value. A sorted set reads back as a hash set,
   which prints its elements in another order, so a digest of the bytes before the trip would not
   match the one restore computes. A value EDN cannot read back, such as an `#object`, is refused
   as `:ledger/unencodable` before anything is written.
3. `export-format` is 2. A format 1 export carries a content hash digest, which this version would
   report as a digest mismatch; it is refused as `:ledger-export/unsupported-format` instead.

## Design Notes

Restore digests the records it read from the file directly. The export's digest is taken over
records that went through the same print-and-read trip, from the same text, so both sides digest
equal structures built the same way. The digest still finds a damaged or edited file, not a forger
who recomputes it, as the namespace docstring says.

Each catch is plain `try` with the reason named: the component has no slingshot dependency
(rule 211, exemption 1). `digest-of` catches only `CharacterCodingException`; `as-restored`
catches `Exception`, since the EDN reader throws a plain `RuntimeException` for a value it cannot
read.

## Behavior Changes

1. An export written before this change no longer restores (unsupported format). Export again
   with this version.
2. An entry holding a Date and an Instant for one moment in one set used to be refused by export
   (`:ledger/no-canonical-form`). It now exports and restores.

## Review Findings

Copilot's first review found one issue, fixed: the digest was taken over a detached copy of the
records, but the document written still shared ordinary `java.util.Date` objects with the store. A
Date changed between hashing and writing made export report success for a file restore then
refused as a digest mismatch. `plain-date` now copies every Date except a `java.sql.Timestamp`,
which export still refuses. A test that moves the source Date between the two encodings failed
before the fix and passes after it.

## Not in This PR

1. Exporting and restoring the journal ledger's history. That is the next PR for this issue.
2. Lease request digests (`lease.clj`) still use the content hash. They name and compare requests
   rather than protect a file, and are unchanged.

## Testing Plan

1. Entries marked with a Date and an Instant for one moment, with `Instant/MAX`, with a set of 1
   and 1.0, and with a sorted set each export and restore as written.
2. An export whose set of 1 and 1.0 is edited to 1.0 is refused as a digest mismatch.
3. Export refuses an entry holding an unpaired surrogate or an `#object` as unencodable, and
   writes no file. Restore refuses an export edited to hold an escaped unpaired surrogate, and
   writes nothing.
4. Mutants: with the old content hash digest, 9 assertions fail and the `Instant/MAX` case throws
   `DateTimeException`; without the read-back step, the sorted-set case fails restore.
5. A source Date changed after export's first encoding leaves the export restorable, with the
   Date as it was.
6. The component's suite passes: 177 tests, 674 assertions.

## Deployment Plan

Nothing deploys. Re-export any ledger export taken before this change.

## Related Issues/PRs

Issue #2506 (agency rows); parent tracker issue #2439. Follows PR #2632.

## Checklist

- [x] Export digest over the records' bytes, with tests and mutants
- [ ] CI green, Copilot threads resolved, squash-merged
