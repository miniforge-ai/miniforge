<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: Durable ledger stores refuse keys their file names would confuse

## Overview

Follow-up to PR #2673, for issue #2506. The file and journal ledger stores name each key's file or
directory by the content hash of the key. For some values that name disagrees with key equality.
Both stores now refuse such keys before touching disk, so two keys share a name exactly when they
are equal.

## Layer

Infrastructure: `ledger.disk`, `ledger.file`, `ledger.journal`, `ledger.chain-files` and
`ledger.history-transfer` in the `agent-environment` component.

Base branch: `main`.

## Motivation

Copilot's last review of PR #2673 asked about a Date key and an Instant key landing in one journal
directory. A probe of the content hash found five disagreements with `=`:

1. `[1]` and `[1N]` are equal but get two names. Two writers using them would each see only their
   own chain, so compare-and-set would not order them.
2. A Date and the Instant for its moment, a float and the double it does not equal, a keyword
   printed with a space and two keywords, and a string holding an unpaired surrogate and `"?"` are
   unequal but get one name. The second key's reads then fail as a broken chain.

Controller keys are `[tenant run task]` UUIDs and never hit either case. The stores are public
interface functions, though, and PR #2673's restore had to work around both cases.

## Changes in Detail

1. `disk/LedgerKey` is a vector of UUIDs, strings, keywords and fixed-width integers. Malli's
   `:int` excludes `BigInt`.
2. `disk/nameable-key?` is true for a `LedgerKey` that encodes and reads back as itself, using the
   existing `lossless-bytes`. That excludes a keyword printed with a space and a string with no
   UTF-8 form.
3. `disk/key-refusal` returns `invalid-input` with detail `:ledger/unnameable-key` for any other
   key. The file store's `read-entry` and `write-entry!`, and the journal's `read-entry`,
   `write-entry!` and `history`, check it before any disk access.
4. `chain-files/name-of` returns nil for a key outside the domain. It no longer catches the content
   hash's exceptions, since nameable keys do not raise them.
5. Restore (`history-transfer`):
   1. An export chain whose key has no name is refused as `:ledger/unnameable-key`, naming the key.
      It was `:history/broken-chain` at revision 1.
   2. `named-apart` is removed. It flagged an export key equal to a destination key under another
      name. Both sides now hold only nameable keys, for which equal keys share a name, so it could
      not fire.
   3. `content-failure` counts duplicate keys only, for the same reason.

## Design Notes

Restricting the domain keeps existing names. Every nameable key is named as before, so stored
ledgers need no migration. Choosing a new naming function that agrees with `=` for every value
would have renamed existing files.

The check is plain `try` around the read-back, since the component has no slingshot dependency
(rule 211, exemption 1). It catches `Exception`: encoding throws `MalformedInputException` for an
unpaired surrogate, and the EDN reader throws a plain `RuntimeException` for a keyword it cannot
read back.

## Behavior Changes

1. A durable store refuses keys outside the domain with `invalid-input`. The controller's ledger
   wrapper reports that as `ledger-unavailable`, with the store's anomaly as data. The memory store
   is unchanged.
2. A journal chain whose first record holds a key outside the domain makes listing refuse as a
   broken chain. Before, a key such as `[(Date. 0)]` was listed. The controller never writes such
   keys.
3. An entries export (`restore-ledger!`) holding such a key is refused while planning, before any
   write.

## Testing Plan

1. For both durable stores, each of six keys (`[1N]`, a Date, an Instant, a float, a keyword with a
   space, an unpaired surrogate) is refused on write, read and history, and nothing is created on
   disk. A key written with a Long reads back through an equal key holding an Integer.
2. Restore refuses an export chain keyed by `Instant/MAX`, a Date or `1N` as unnameable before any
   write. A record keyed `[1N ...]` inside a chain keyed `[1 ...]` is still a misplaced chain.
3. Ten mutants, each run against the journal and history-transfer tests, and each failing them:
   1. No refusal anywhere.
   2. Each of the five store checks removed alone (file read and write, journal read, write and
      history).
   3. The schema only, without the read-back.
   4. The read-back only, with any vector.
   5. Any number instead of fixed-width integers.
   6. The old `name-of`, which named any vector the content hash could print.
4. The component's suite passes: 191 tests, 798 assertions.

## Deployment Plan

Nothing deploys.

## Related Issues/PRs

Issue #2506 (closed); parent tracker issue #2439. Follows PR #2673.

## Checklist

- [x] Key domain check in both durable stores, with tests and mutants
- [ ] CI green, Copilot threads resolved, squash-merged
