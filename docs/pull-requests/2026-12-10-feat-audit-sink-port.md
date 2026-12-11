<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(audit-sink): the AuditSink port, a chained sink and an in-memory fake

## Overview

This PR adds the `audit-sink` component: the `AuditSink` port from the
hosting-target contract (need 5), a sink that chains its entries and checks
them against a checkpoint in a `LedgerStore`, and an in-memory entry store
to run it as a fake. API surface class 1: in-process protocols and EDN
values.

## Motivation

Issue #2734 asks for a port, a fake, a local adapter and a conformance
fixture for each need a hosting target must meet. The audit sink is where
miniforge keeps records outside its own process. This PR is the first of
three for it: the port and its logic. The conformance fixture and the
directory adapter follow.

## Layer

Domain and application: the port, the chain rules and the append protocol.
No adapter touches disk or network here.

## Changes in Detail

1. `interface/protocol.clj`: the `AuditSink` protocol.
   1. `append!` takes a map that EDN reads back equal. It returns a
      receipt, `{:audit/sequence n :audit/digest hex}`, or an anomaly.
   2. `read-range` returns the entries from `start` up to `end`, after
      checking the whole chain. A broken chain gives
      `:anomalies.audit-sink/chain-broken`, naming the entry and the fault.
2. `entry.clj`: an entry's text is the canonical EDN of its sequence
   number, its record and the digest of the entry before it.
   1. Texts are written with `*print-namespace-maps*` false, so a text
      reads back the same in a REPL thread.
   2. `decode` returns nil for any text that is not an entry, including one
      that overflows the reader's stack.
   3. `decode` also refuses text that UTF-8 cannot carry unchanged. A lone
      surrogate writes as `?`, so swapping one for a stored `?` would keep
      the digest.
   4. A record is accepted only if it reads back equal. A `Date` reads back
      as an `Instant`, so it is refused; an `Instant` is kept. A record
      nested deep enough to overflow the stack while being written is
      refused.
3. `chain.clj`: `walk` checks each link and then the last entry's digest
   against the checkpoint. A rewritten, missing or moved middle entry breaks
   a link. Deleted newest entries or a rewritten last entry show against the
   checkpoint.
4. `checkpoint.clj` and `append.clj`: the append protocol over a
   `LedgerStore` key per sink.
   1. An append writes the next entry's text into the checkpoint as
      pending, by compare-and-set. It then stores the entry, then moves the
      checkpoint to the entry's receipt.
   2. Whoever finds an entry pending stores it first, so a crash mid-append
      loses nothing. Racing appends each store once, or one gets the
      ledger's conflict anomaly, to retry.
   3. An entry stored past the checkpoint without being named pending stops
      appends with `:chain/unclaimed`, even one holding the record being
      appended.
   4. Before it claims, an append looks for an entry at the next sequence.
      If the checkpoint has moved since it was read, another append stored
      that entry, and this append starts again.
   5. A checkpoint of a shape no sink writes is refused, on read and append.
      A receipt or pending key present with nil counts as the wrong shape.
5. `store.clj` and `memory.clj`: the `EntryStore` protocol (`entry-text`,
   `store-new!`, create-only) and an in-memory store over an atom.
6. `interface.clj`: `chained-sink`, `memory-entries` and `memory-sink`.
7. Registration: root `deps.edn` paths, the `agent-environments` project
   and its `workspace.edn` brick list.
8. The hosting-target contract names the component, and says the ledger
   keeps the newest receipt and the pending entry.

## Testing Plan

1. `interface_test.clj` runs against the in-memory sink.
   1. Appends number from 1, and ranges read back in order.
   2. An `Instant` reads back equal. A `Date`, a non-map, an object, keys
      that write as one instant, a lone surrogate and a deep nesting are
      refused.
   3. Invalid ranges are refused.
   4. Each tampering is found on read, with its entry and fault: rewritten
      middle, unreadable middle, reformatted middle, rewritten last, deleted
      newest, deleted middle, moved, and deeply nested. A stored `?`
      swapped for a lone surrogate is refused.
   5. A rewritten last entry that still links fails against the checkpoint.
   6. An entry stored without the checkpoint stops appends, including one
      holding the record being appended.
   7. An append that finds the next entry stored by another append, after
      reading the checkpoint, is stored after it.
   8. An entry stored without a claim between an append's claim and its
      store fails the append, and the stored entry stays.
   9. An entry store whose reads fail stops the append with its anomaly.
      So does a ledger whose read fails after the append finds an entry
      past an absent checkpoint.
   10. A pending entry is stored by the next append.
   11. Forty racing appends keep one chain.
   12. A record appended with namespace maps on reads back with them off.
   13. A checkpoint of the wrong shape is refused, including nil keys.
2. Mutations, each applied in memory and run once against the tests:
   1. Caught, twenty: no checkpoint check; no link check; no sequence
      check; no canonical-text check; no UTF-8 check; no stack-overflow
      catch on read, or on write; no catch when writing a record; the
      caller's printer binding reaching the check; no settling of a pending
      entry; no checkpoint shape check; no look for an entry before the
      claim; that look ignoring a moved checkpoint, a store's anomaly, or a
      ledger's; a receipt or pending key present with nil accepted; a
      settle failure reported as the claimed receipt; a store that
      overwrites; `store-once!` ignoring a taken sequence.
   2. The canonical-text mutation survived the first run, so the
      reformatted-middle test was added. It now catches it.
   3. Once appends looked for an entry before claiming, the overwriting
      store and the settle failure survived. The test that stores an entry
      between the claim and the store now catches both.
3. The suite passes: 12 tests, 57 assertions.

## Deployment Plan

Nothing calls the sink yet. The conformance fixture and the directory
adapter come next, then a caller.

## Known gaps

1. An append whose entry store fails after its claim returns that anomaly.
   The entry stays pending in the checkpoint, and the next append stores
   it. A caller that retries such an anomaly appends the record twice.
   The in-memory store cannot fail, so this needs a store that can. The
   directory adapter's PR decides how an append reports that case.

## Related Issues/PRs

1. Part of #2734 (delivery item 2).
2. Builds on #2760, which keeps the caller's printer bindings out of
   `content-hash`.

## Checklist

- [x] Port, chained sink and in-memory fake
- [x] Tampering, crash and race cases tested
- [ ] Conformance fixture (next PR)
- [ ] Directory adapter (after the fixture)
