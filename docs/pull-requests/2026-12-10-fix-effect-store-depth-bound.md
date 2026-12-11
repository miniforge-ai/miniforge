<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(effect-transaction): the store refuses a record nested past its depth bound

## Overview

The effect-transaction store now refuses a record nested deeper than `wire-text/max-depth` (64 levels) before
it normalizes or prints it. It returns an `:invalid-input` anomaly with subtype
`:anomalies.effect-transaction/too-deep` and writes nothing. Before, such a record threw StackOverflowError out of
`propose!` and every lifecycle write.

## Motivation

`wire-text/walk-keys-kept` (#2753) recurses once per level of nesting, with no bound. `normalize-instants` and
`print-wire` both use it, and `persistence/persist!` calls both on every record it writes. The printer and the
EDN reader also recurse once per level.

`propose!` with a `:proposal` nested about 100,000 levels deep passes schema validation, since
`:effect/proposal` is `[:map-of :keyword any?]`, and goes straight to `store/create!`. The walk then throws
StackOverflowError. That is an Error, so `persist!`'s `catch Exception` does not catch it, and neither does a
caller. It escapes `propose!` instead of returning an anomaly. A lifecycle write fails the same way when an
effect's report or a reconciliation probe's answer carries a value nested that deep in `:effect/observed`.

## Changes in Detail

1. `wire-text`:
   1. `max-depth`, 64: the deepest nesting the store writes.
   2. `max-parts`, 1,000,000: the most parts the check visits in one value.
   3. `past-bound`: nil when a value is within both bounds, else `:depth` or `:parts`. It counts depth as
      runtime-signing's canonical encoder does: the value is depth 0, and a map's keys and values, and a set's or
      sequence's items, sit one level below it. A Java map or collection counts the same way, since the printer
      writes it as an EDN one. It keeps one frame per level on the heap, not the stack: a depth and the parts at
      that depth not yet visited. It takes one part at a time, stops at the first part past the depth bound, and
      stops once it has taken `max-parts` parts, without realizing the rest of a collection. So the check cannot
      overflow, and it always ends: an infinite sequence such as `(repeat :leaf)` is refused at the depth bound
      when it sits there (Copilot's review of the first version, which queued every child of a part before
      checking any, found that it realized such a sequence until the heap ran out), and by the part count when it
      sits above it.
   4. The `normalize-instants` and `print-wire` docstrings say to check `past-bound` first.
2. `persistence/persist!` checks `past-bound` before it normalizes the record. A record past a bound gets an
   `:invalid-input` anomaly, with data `:effect/id`, `:effect/max-depth` and `:effect/max-parts`, and nothing is
   written. Past the depth bound its subtype is `:anomalies.effect-transaction/too-deep` (catalog message
   `:store/too-deep`); past the part count, `:anomalies.effect-transaction/too-large` (`:store/too-large`). The
   write itself moved to a new `write-record!`, unchanged.

### The bound

`max-depth` is 64, the same as runtime-signing's canonical-encoder bound:

1. It must be at least 64. A record the runtime signs nests no deeper than that encoder accepts, and the store
   must store it. On #2275's branch, `bind` checks the whole record against 64, the record at depth 0, and the
   store counts the same way, so every record `bind` accepts passes the store's depth check. The part count
   is a separate bound: a shallow signed record holding more than `max-parts` parts is still refused as
   `too-large`.
2. It should be well under the depth at which the walk overflows. Measured on JDK 21 (Temurin 21.0.6, macOS
   aarch64), one value per run on a fresh thread:

   | Stack   | Nesting  | `normalize-instants` | `print-wire` | `read-wire` |
   |---------|----------|----------------------|--------------|-------------|
   | 256 KiB | vectors  | 86                   | 88           | 377         |
   | 256 KiB | maps     | 77                   | 77           | 1,248       |
   | 1 MiB   | vectors  | 2,144                | 2,144        | 12,858      |
   | 1 MiB   | maps     | 1,608                | 1,608        | 5,790       |

   The 256 KiB runs came first, mostly before the JIT had compiled the walk, and cost about 3 KiB of stack per
   level; the 1 MiB runs came after, at about 0.6 KiB per level. (Nested sets, run between the two, reached about
   300 levels on 256 KiB as the JIT caught up.) Code that has not yet been compiled is the case to plan
   for: the first write in a process runs it. At 3 KiB per level, 64 levels take about 200 KiB, a fifth of a
   1 MiB stack (the JVM default on Linux x64), leaving the rest for the caller's own frames. 256 levels would
   take about 750 KiB.
3. Records the repo writes nest a few levels. Across the consumer test run below, the store checked 382
   records, and the deepest sat 5 levels down.

It is a documented `def`, not configuration: effect-transaction has no config file, and the value guards the
stack rather than tuning behavior (rule 007 lists such guards as code constants). Raising it brings the overflow
back; lowering it below 64 would refuse records the runtime signs.

### Write paths covered

Every record write goes through `persist!`, so every one gets the bound:

1. Create: `propose!` → `store/create!` → `persistence/create!`.
2. Transition: `store/transition!` → `persistence/replace!`.
3. Commit: `commit!` and `commit-current!` write the `:committing` claim, the effect's outcome, or a refusal
   through `record/advance!` → `store/transition!`.
4. Observe: `reconcile!` writes the probe's answer through `record/advance!` → `store/transition!`.

A refused lifecycle write leaves the stored record as it was. When `commit!`'s outcome write is refused, the
effect has already run: the record stays `:committing`, a reconcilable state, and `commit!` returns the
`too-deep` anomaly, as it returns `write-failed` when that write fails for another reason. Callers already treat
any anomaly from `commit!` as a refused commit (`merge-governed/commit-authority!`, for one). The category is
`:invalid-input`, as for a create, because the record is what is wrong; it does not mean the effect did not run.

Not covered: reading. `read-record` and `list-records` read through `clojure.edn`, which has no depth option. A
file the store wrote is within the bound. A deeper file can only come from outside the store, or from a build
before this change that wrote a record its stack allowed; such a record still reads if its depth fits the
stack, but its next lifecycle write is refused. Other values the printer recurses into, such as an atom's value
or an exception's data, are not counted; the store cannot read those back in any case.

An infinite sequence shallower than the depth bound passes it, since all its items sit within it. Before this
change the walk realized such a sequence until the heap ran out and threw OutOfMemoryError. A depth check alone
would loop on it without allocating, so the write would never return. `max-parts` ends that walk and refuses the
record as `too-large`. A million parts is a guard on the check's running time, not a size the store expects: the
check visits that many in well under a second.

## Testing Plan

New test namespace `effect-transaction.depth-bound-test`:

1. `proposal-nested-far-past-the-bound-is-refused-test`: `propose!` with no envelope and a proposal nested
   100,000 vectors deep returns `:invalid-input` with subtype `too-deep`, and the store holds no record.
2. `record-at-the-bound-stores-and-reads-back-test`: a proposal whose deepest part sits exactly at `max-depth`,
   its levels cycling through map value, map key, set, list and vector, is stored and reads back equal. The test
   also runs at runtime-signing's 64 by its own constant, so lowering `max-depth` below 64 fails it.
3. `record-one-level-past-the-bound-is-refused-test`: the same shape one level deeper is refused and nothing is
   stored; so is a chain of `java.util.ArrayList`s one level past the bound.
4. `lifecycle-write-past-the-bound-is-refused-test`: `store/transition!` to a record whose `:effect/observed`
   sits one level past the bound is refused, and the stored record is unchanged.
5. `commit-refuses-an-observation-nested-past-the-bound-test`: an effect that reports an observation nested
   100,000 levels deep gets the `too-deep` anomaly from `commit!`; the record stays `:committing` with no
   `:effect/observed`.
6. `reconcile-refuses-an-answer-nested-past-the-bound-test`: a probe answer nested 100,000 levels deep gets the
   `too-deep` anomaly from `reconcile!`; the record stays `:unknown-outcome`, unchanged.
7. `infinite-sequence-at-the-bound-is-refused-test`: `(repeat :leaf)` at depth `max-depth` in a proposal is
   refused with `too-deep`, and nothing is stored. The proposal runs in a future dereferenced with a 10-second
   timeout, so a walk that realizes the sequence fails the test instead of hanging the suite.
8. `parts-past-the-bound-are-refused-test`: `past-bound` admits a value of exactly `max-parts` parts, itself one
   of them, and returns `:parts` for one part more.
9. `infinite-sequence-above-the-bound-is-refused-test`: `(repeat :leaf)` as a proposal value, every item within
   the depth bound, gets the `too-large` anomaly within the same 10-second timeout, and the store holds no
   record.

Results on the JVM with `clojure -M:dev:test`:

1. effect-transaction, all 11 test namespaces, and phase-opsv's `pr-boundary-test`: 112 tests, 427 assertions,
   0 failures, 0 errors.
2. The consumers, 147 namespaces: every test namespace in phase-opsv, opsv-actuation, opsv-provider-github,
   phase-deployment, release-executor, decision-envelope and execution-grant, and pr-lifecycle's seven
   `merge*` namespaces. 1079 tests, 5417 assertions, 0 failures, 0 errors. With the depth check wrapped to
   record each record's depth, the store checked 382 records; the deepest sat 5 levels down. This run was on the
   first commit, before the check took one part at a time; the count it reports does not depend on that.
3. Mutants, each loaded over the source in one JVM and run against `depth-bound-test`; all killed:
   1. `persist!` skips the check: 3 errors (StackOverflowError in the 100,000-deep propose, commit and
      reconcile tests) and failures in the past-the-bound, lifecycle and infinite-sequence tests.
   2. The depth check never refuses: the same 3 StackOverflowErrors and the same failures.
   3. Refuses at the bound (`<=`): `record-at-the-bound-stores-and-reads-back-test` fails.
   4. Admits one level past the bound: the past-the-bound, lifecycle and infinite-sequence tests fail.
   5. Java collections not counted: the `ArrayList` case of the past-the-bound test fails.
   6. Map keys not counted: the past-the-bound and lifecycle tests fail, and the commit and reconcile tests
      throw StackOverflowError.
   7. `max-depth` 63: the at-the-bound test fails at runtime-signing's 64.
   8. The first version's eager `into` restored: `infinite-sequence-at-the-bound-is-refused-test` fails on its
      timeout instead of hanging.
   9. The part count removed: `infinite-sequence-above-the-bound-is-refused-test` fails on its timeout, and
      `parts-past-the-bound-are-refused-test` fails.

## Deployment Plan

No migration. A record already on disk deeper than 64 levels still reads; its next lifecycle write is refused.

## Related Issues/PRs

1. PR #2753 added `wire-text` and `walk-keys-kept`.
2. PR #2275 (open, `feat/signed-envelopes`) fixes the envelope path only: its `bind` checks runtime-signing's
   new `within-depth?` (bound 64) before it normalizes a proposal that carries an envelope. This PR does not
   depend on it, and covers every write, envelope or not. Merging the two:
   1. Both change `persistence/persist!`. #2275 passes it an `encode` function and returns its `unstorable`
      anomaly when `encode` returns nil. Keep this PR's depth check first, and put #2275's normalize, encode and
      `unstorable` branch in `write-record!`. `stored-bytes/lossless` reads the bytes back through the same EDN
      reader, which has no depth bound either, so it needs the check before it.
   2. The refusals stay distinct: `too-deep` and `too-large` for any write past a bound, `unstorable` for a
      create whose bytes would read back changed.
   3. #2275's `within-depth?` and this PR's `past-bound` count maps, sets and sequences the same way and share
      the bound 64, so every record `bind` accepts passes the store's depth check. The signer has no part
      count, so a signed record past `max-parts` is still refused as `too-large`. This one also counts Java maps
      and collections, which the signer refuses outright.
   4. The catalog entries sit on different lines: `:store/too-deep` after `:store/lock-conflict`, #2275's
      `:store/unstorable` after `:store/write-failed`.

## Checklist

- [x] New tests pass; the effect-transaction suite and `pr-boundary-test` pass
- [x] Each mutant of the bound fails the new tests
- [x] Each commit under 200 reportable lines
- [ ] CI green
- [ ] Copilot review addressed
