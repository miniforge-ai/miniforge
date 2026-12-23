<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(audit-sink): a conformance fixture for audit sink adapters

## Overview

This PR adds `run-conformance` to the `audit-sink` interface. It runs the
checks the hosting-target contract sets for need 5 against any `AuditSink`
adapter. The in-memory sink passes them all. API surface class 1:
in-process protocols and EDN values.

## Motivation

Issue #2734 asks for a port, a fake, a local adapter and a conformance
fixture for each need. The port and the in-memory fake came in #2774. This
is the second of three PRs for the audit sink; the directory adapter
follows and must pass this fixture. A target owner's adapter, such as an
object store with retention locks, qualifies the same way.

## Layer

Application: a test fixture over the port. It touches no disk or network
itself.

## Changes in Detail

1. `conformance.clj`: the fixture. `conformance/checks.clj` holds what it
   appends, how it tampers, and how it judges a read.
   1. A target is a map. `:open` opens a sink over the target's storage;
      opening again stands for a restart.
   2. Two optional hooks tamper with what the target stores. `:rewrite!`
      stores, in an entry's place, a well-formed entry for another record,
      linked to the entry before. `:delete!` removes an entry. Only the
      adapter's owner knows its storage, so the target supplies them.
   3. A hook returns `tamper-refused` when the storage refused the change,
      as a retention lock does. Need 5 allows refusing instead of
      detecting.
   4. Each check makes a fresh target, appends three records, and reads
      through a sink opened after the appends.
2. The checks:
   1. `:check/append-read-roundtrip`: a fourth record is appended after a
      restart. Receipts number all four from 1, with distinct digests.
      After another restart, all four read back with those numbers and
      digests, and a one-entry range reads back alone.
   2. `:check/rewritten-middle-entry-detected`,
      `:check/rewritten-last-entry-detected` and
      `:check/deleted-newest-entries-detected`: after the tampering, two
      reads, each the first through a sink opened for it. One ends at the
      middle entry, before any tampered one; the other reads every entry.
      Both must be `chain-broken` anomalies that `anomaly/anomaly?`
      accepts, since `read-range` checks the whole chain for any range. A sink of its own keeps a failure the
      full read found from answering the bounded one.
      `:chain/fault` is detail only, since `read-range` does not promise
      one.
   3. After a refusal, the check passes only if both reads still give back
      their records as appended. Deleting two entries counts as refused
      only when both deletions were refused.
3. Outcomes are `:check/passed`, `:check/failed` or `:check/unrun`, as in
   `agent-environment`'s fixture. A detection check whose hook the target
   lacks is unrun, never passed. A check that throws fails, and the rest
   still run. Making the target is inside that boundary.
4. `interface.clj`: `run-conformance`, which calls the fixture, and
   `tamper-refused`.
5. The hosting-target contract names the fixture under need 5.

## Design

1. The target supplies the tampering, as hooks in a map. The easier
   option was a fixture that edits each kind of storage itself. It would
   need a branch per adapter, and an owner's adapter could not qualify
   without changing the fixture.
2. Checks return plain maps. A check that throws becomes a failed result,
   so one broken adapter call cannot hide the other checks.
3. A refusal is the hook's own report. The fixture checks that the
   records are intact afterwards, not that the storage would refuse
   anyone else. A qualifying hook should try the change as the identity
   the target must refuse.
4. Imports point one way, with no cycle:
   `interface` → `conformance` → `conformance.checks` → `anomaly.interface`,
   `conformance` → `interface.protocol`, and `interface` →
   `conformance.checks` for `tamper-refused`.

## Testing Plan

1. `conformance_test.clj` runs the fixture against nineteen targets,
   most defined in `conformance_targets.clj`.
   1. The in-memory sink passes every check. Each detection comes from its
      own fault: `:chain/unlinked` for the middle entry,
      `:chain/checkpoint-mismatch` for the last, `:chain/missing` for the
      deleted ones.
   2. A sink with a write cache, serving reads from its own appends until
      a restart, passes every check. A fixture that read without a restart
      would fail it.
   3. A sink that reads back whatever it holds passes the roundtrip and
      fails every detection check.
   4. Four sinks fail the roundtrip:
      1. One numbers from 1 again after a restart.
      2. One loses appends made after a restart.
      3. One gives every entry the same digest.
      4. One reads past a range's end.
   5. A target with no hooks leaves the detection checks unrun.
   6. A sink that throws fails each check, and all four still run. So
      does a `make-target` that throws.
   7. Storage that refuses every rewrite and deletion passes every check,
      each detection by its refusal.
   8. Hooks that make each change but report it refused fail every
      detection check.
   9. Storage that keeps the newest entry and deletes the others passes.
      The deletion is detected as `:chain/missing`, not taken as refused.
   10. A sink whose chain-broken anomalies name no fault passes every
       check.
   11. A sink whose bounded reads check the chain only up to the range's
       end passes the roundtrip and fails every detection check.
   12. Hooks that report a refusal for a change they made fail every
       detection check over that sink too, where the bounded read looks
       clean.
   13. Storage that refuses every change, over a sink that reads past a
       range's end, fails every check.
   14. A sink whose bounded reads stop at the end, and which repeats a
       failure an earlier read through it found, fails every detection
       check.
   15. A sink whose anomalies are maps holding only the chain-broken
       subtype fails every detection check.
2. Mutations of the fixture, each run once against both test namespaces.
   All twenty-two are caught:
   1. A detection check passing without a chain-broken read.
   2. A missing hook passed instead of unrun.
   3. No catch around a check, or a target made outside it.
   4. No restart before the roundtrip's fourth append, or before its
      read.
   5. The roundtrip ignoring its numbering, its whole read, or its
      one-entry range.
   6. Receipts' digests not checked.
   7. No middle rewrite, or no last rewrite.
   8. Deleting only the newest entry instead of the two newest.
   9. A detection check reading through the sink that appended, or both
      reads through one sink.
   10. A refusal ignored, or accepted without either read-back.
   11. One deletion refused taken as both refused.
   12. A chain fault required, or a map holding only the subtype
       accepted.
   13. The bounded read not required to be chain-broken.
3. The existing `interface_test.clj` passes unchanged.

## Deployment Plan

Nothing calls the fixture outside tests yet. The suite command that runs
every need's fixture against a configured target is a later PR.

## Related Issues/PRs

1. Part of #2734.
2. Builds on #2774, the port and the in-memory fake.

## Checklist

- [x] Fixture with the contract's three detection checks and a roundtrip
- [x] In-memory sink passes it
- [x] Tests show each check can fail
- [ ] Directory adapter (next PR)
