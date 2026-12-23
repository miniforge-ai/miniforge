<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(effect-transaction): write nested instants the store can read back

## Overview

The effect-transaction store now prints every `inst?` value in a record as `#inst "<ISO-8601>"`, wherever it
sits, and reads `#inst` back as a `java.time.Instant`. Before, an Instant outside the two top-level instant
fields printed as `#object[java.time.Instant ...]`, and every later read of that record failed. A write now
returns the record with every instant an Instant, as a later read gives it back. Fixes #2745.

## Motivation

`persistence/persist!` wrote `(pr-str (codec/->wire record))`. `codec/->wire` turns only `:effect/at` and
`:effect/updated-at` into ISO text. phase-opsv records anomalies in `:effect/observed`, for example
`{:opsv/dispatch-refusal failure}` from `boundary/kubernetes-forward-dispatch/refused`, and an anomaly carries
`:anomaly/at`, an Instant. The store wrote such a record and then could not read it:

1. `read-record` returned a `:anomalies.effect-transaction/read-failed` fault for that transaction.
2. `list-records` returned that fault for the whole directory, so one such record hid every other record.
3. The next compare-and-set on that transaction failed the same way.

A caller's printer bindings also reached the store: with `*print-length*` or `*print-level*` bound, `pr-str`
wrote `...` or `#` into the file and the record did not read.

## Changes in Detail

1. New namespace `effect-transaction.wire-text`:
   1. `print-wire`: the EDN text for a wire value. It walks the value, replaces each `inst?` with an `#inst`
      tagged literal, and prints it under fixed printer bindings (`*print-length*` and `*print-level*` nil,
      `*print-meta*`, `*print-namespace-maps*` and `*print-dup*` false, `*print-readably*` true).
   2. `read-wire`: `edn/read-string` with `#inst` read by `Instant/parse`. `#uuid` keeps its default reader.
   3. `normalize-instants`: a value with every `inst?` in it as the Instant `read-wire` gives back for it.
      A `java.sql.Timestamp` converts through its own `.toInstant`, which keeps its nanoseconds; any other `inst?`
      goes through `inst-ms`. A general `Date` branch would call `.toInstant` on a `java.sql.Date`, which throws.
   4. Both walks go through `walk-keys-kept`, which works as `clojure.walk/postwalk` does except that it
      rebuilds a sorted map or set as a plain one first, and throws when a map or set would lose an entry
      (see below). The exception carries the catalog message `:store/instant-keys-collide`.
2. `persistence/read-file` and `persistence/persist!` call `read-wire` and `print-wire` in place of
   `edn/read-string` and `pr-str`. `persist!` normalizes the record first, writes that, and returns it, so
   `create!` and `replace!`, and through them `propose!` and every lifecycle change, return the record as a later
   read gives it back. The codec is unchanged: the top-level instant fields are still written as ISO text. Both
   `try` forms now say why they are plain `try` (rule 211, case 1: no slingshot dependency).
3. The stale assertion message in `store-test` ("EDN has no Instant reader") now says what still holds: a
   top-level instant field crosses as ISO-8601 text.

### What a nested Date reads back as

A `java.util.Date` reads back as the Instant of the same moment, not as a Date. One `#inst` tag cannot carry two
types, and the store already read top-level Dates back as Instants (`both-inst-types-round-trip-test`).

The equality between the record a write returns and the record read back matters, so the write returns the
record with its Dates already turned into Instants:

1. opsv-actuation's `substituted-valid-authority-is-refused-before-claim-test` asserts that `propose!`'s return
   equals the durable record. Its proposal holds a Date: `governance/receipt` turns `:envelope/at` into one
   (`portable-time`). With the Date returned as given, that test failed against the Instant read back.
2. A returned record is the expected value a caller would pass to the next compare-and-set in
   `store/transition!`. Every exposed lifecycle path (`commit!`, `commit-current!`, `reconcile!`) reloads the
   record before its first compare-and-set, so none was found comparing a Date against an Instant, but the
   returned record now matches the durable one whatever the caller does with it.

Behavior change: a caller that passes a Date anywhere in a record gets an Instant there in the returned record.
`record/propose!` already did this for `:effect/at`. For opsv-actuation, the commit-time check `content-bound?`
recomputes `:pr/governance-hash` from the record read back; `content-hash` renders a Date and an Instant of the
same moment identically, so the hash still matches, and the `AllowingEnvelope` schema takes any `inst?`.

### Old records

Records already on disk still read. They hold top-level instants as ISO text, which the codec still parses,
and can hold a nested Date in Clojure's own `#inst "...-00:00"` form, which `Instant/parse` accepts on JDK 21,
the version CI runs. A record that held a nested Instant was never readable, so none needs migrating. A nested
Date in an old record now reads back as an Instant instead of a Date.

### Sorted collections and colliding keys

1. EDN has no sorted map or set, so one already read back as a plain one. Both walks now rebuild it as a plain
   one before replacing its instants. Before, the walk kept the comparator: the printer's `#inst` literals are not
   `Comparable`, so a sorted set of Dates, which wrote before this PR, made the write fail. A sorted set with a
   comparator written for Dates failed on the Instants normalization put in it.
2. A Date and an Instant of the same moment are two distinct keys in a map or two elements in a set, but they
   normalize to one Instant and print as one `#inst`. Before this PR such a record wrote and then failed to read;
   with the first version of this PR the map or set silently lost an entry. Now the walk throws, and `persist!`
   returns its write-failed anomaly before anything is published.

## Testing Plan

New test namespace `effect-transaction.nested-instant-test`:

1. `lifecycle-record-holding-an-anomaly-reads-back-as-written-test`: a `:failed` record written through
   `store/transition!` (`replace!`) with an anomaly in `:effect/observed` reads back equal, lists, and takes the
   next compare-and-set.
2. `proposal-holding-a-nested-instant-reads-back-as-written-test`: `create!` with a nanosecond Instant nested in
   `:effect/proposal` reads back equal.
3. `nested-date-reads-back-as-an-instant-test`: a Date in `:effect/observed` reads back as the Instant of the
   same moment, the record the write returned equals the record read back, and it takes the next
   compare-and-set.
4. `record-in-the-old-format-still-reads-test`: the exact text the store wrote before this change (namespaced
   map syntax, ISO text at the top level, a nested Date as `#inst "...-00:00"`) reads back.
5. `caller-printer-bindings-do-not-change-the-written-record-test`: `create!` under `*print-length*` 1 and
   `*print-level*` 1 writes the whole record.
6. `sorted-collections-of-instants-read-back-as-written-test`: a sorted set of Dates, a sorted map keyed by
   Instants and a sorted set whose comparator takes only Dates write, and read back as plain ones equal to the
   record the write returned.
7. `a-date-and-an-instant-of-one-moment-as-two-keys-are-refused-test`: such keys in a map, on a lifecycle write,
   and in a set, on a create, give the write-failed anomaly; the durable record is unchanged, or absent.
8. `nested-timestamp-keeps-its-nanoseconds-test`: a `java.sql.Timestamp` of `...01.123456789Z` nested in a
   proposal comes back from `create!` and from a read as that exact Instant.

Results on the final tree, run on the JVM with `clojure -M:dev:test`:

1. effect-transaction, 9 namespaces: 92 tests, 336 assertions, 0 failures.
2. The consumers, 142 namespaces: phase-opsv, opsv-actuation, phase-deployment, release-executor,
   decision-envelope, execution-grant and pr-lifecycle's seven `merge*` namespaces. Run together with item 1:
   1146 tests and 5600 assertions in all, 0 failures.
3. Mutant with `persistence.clj` reverted to main: 7 failures, all in the new namespace. Every other test passes.
4. Mutant with only the normalized return reverted (`persist!` returns the caller's record): 2 failures, both in
   `nested-date-reads-back-as-an-instant-test`. Before the return was normalized, the consumer run failed one
   test, opsv-actuation's `substituted-valid-authority-is-refused-before-claim-test`.
5. Mutant with sorted collections walked as they are (no `unsorted`): 3 failures, all in
   `sorted-collections-of-instants-read-back-as-written-test`.
6. Mutant with the entry-count check removed: 4 failures, all in
   `a-date-and-an-instant-of-one-moment-as-two-keys-are-refused-test`.
7. Mutant with the Timestamp branch removed: 1 failure, in `nested-timestamp-keeps-its-nanoseconds-test`.

## Deployment Plan

No migration. Records written before this change still read. If this change is rolled back, the older version
reads each nested `#inst` this one wrote as a `java.util.Date`, truncated to milliseconds. A nested instant after
year 9999 does not read there; before this change no nested Instant read at all.

## Related Issues/PRs

1. Issue #2745: this fix.
2. PR #2275 (open, `feat/signed-envelopes`) adds `stored-bytes` and makes `create!` refuse a record whose bytes
   do not read back unchanged. Merging it on top of this PR:
   1. Its private `print-wire` and `read-wire` can call `wire-text/print-wire` and `wire-text/read-wire` and
      convert to and from UTF-8 bytes. The fixed printer bindings are already in `wire-text`.
   2. In `persistence.clj`, take its `read-file`. In `persist!`, keep this PR's `normalize-instants` step and
      pass its result, not the caller's record, to `encode`. `lossless` compares the wire value with what its
      bytes read back as, under `=`; given the caller's record, `create!` would refuse opsv-actuation's
      proposals, whose `:envelope/at` is a Date that reads back as an Instant.
   3. Its `codec` entry for `[:effect/envelope :envelope/at]` is no longer needed, since the printer carries
      that instant as `#inst`. Keeping it is harmless.

## Checklist

- [x] New tests fail on main and pass with the fix
- [x] Records in the old format still read
- [x] Each commit under 200 reportable lines
- [ ] CI green
- [ ] Copilot review addressed
