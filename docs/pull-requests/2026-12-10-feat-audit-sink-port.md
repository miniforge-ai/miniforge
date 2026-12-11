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
   3. A record is accepted only if it reads back equal. A `Date` reads back
      as an `Instant`, so it is refused; an `Instant` is kept.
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
      appends with `:chain/unclaimed`.
   4. A checkpoint of a shape no sink writes is refused, on read and append.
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
   2. An `Instant` reads back equal. A `Date`, a non-map, an object, and
      keys that write as one instant are refused.
   3. Invalid ranges are refused.
   4. Each tampering is found on read, with its entry and fault: rewritten
      middle, unreadable middle, reformatted middle, rewritten last, deleted
      newest, deleted middle, moved, and deeply nested.
   5. A rewritten last entry that still links fails against the checkpoint.
   6. An entry stored without the checkpoint stops appends.
   7. A pending entry is stored by the next append.
   8. Forty racing appends keep one chain.
   9. A record appended with namespace maps on reads back with them off.
   10. A checkpoint of the wrong shape is refused.
2. Mutations, each applied in memory and run once against the tests:
   1. Caught, twelve: no checkpoint check; no link check; no sequence
      check; no canonical-text check; no stack-overflow catch; no catch
      when writing a record; the caller's printer binding reaching the
      check; no settling of a pending entry; no checkpoint shape check; a
      settle failure reported as the claimed receipt; a store that
      overwrites; `store-once!` ignoring a taken sequence.
   2. The canonical-text mutation survived the first run, so the
      reformatted-middle test was added. It now catches it.
3. The suite passes: 9 tests, 44 assertions.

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
