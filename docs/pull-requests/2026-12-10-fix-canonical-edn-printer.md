<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(content-hash): pin printer settings in canonical-edn

## Overview

`canonical-edn` printed with whatever printer bindings the calling thread
had, so the same value could give different EDN and a different
`content-hash`. The interface now binds the printer settings canonical
EDN needs around both calls.

## Motivation

A review of #2744 found that admission hashes and wire EDN depend on the
caller's printer state. Checked under `clojure -M -e`:

1. `clojure.main` binds `*print-namespace-maps*` true for `-m`, `-e` and
   scripts, so `{:a/x 1 :a/y 2}` canonicalizes to `#:a{:x 1, :y 2}` there
   and to `{:a/x 1, :a/y 2}` under a test runner.
2. A bound `*print-length*` of 1 turns `[1 2 3]` into `[1 ...]`, which
   is no longer the value and does not read back.

`agent-environment`'s ledger printing, `file-durability` and
`effect-transaction` already bind these settings around their own
printing for the same reason. Other `content-hash` callers did not.

## Changes in Detail

1. The interface's `canonical-edn` and `content-hash` bind
   `*print-length*` and `*print-level*` to nil, `*print-meta*`,
   `*print-dup*` and `*print-namespace-maps*` to false, and
   `*print-readably*` to true around the `core` call. The canonical walk,
   including its comparator's `pr-str` fallback, runs inside the binding.
   Nothing outside the component calls `core` directly.
2. The binding sits in the interface because `core.clj` predates the
   three-layer rule: it has five layers, and any edit to it fails
   stratum-lint's SL003 until the namespace is split.
3. Both docstrings say the output does not depend on printer bindings.

## Testing Plan

1. `printer-settings-test`: under each of seven bindings (namespace maps
   true and false, a length limit, a level limit, metadata, `print-dup`,
   unreadable strings), `canonical-edn` and `content-hash` equal their
   unbound results. The value holds a namespaced map, a string with a
   newline, a deep vector and a symbol carrying metadata. Against the old
   `canonical-edn`, every row fails.
2. The canonical EDN of a namespaced map reads back as the value.
3. The existing `content-hash` tests pass (46 tests).

## Deployment Plan

None. Output under default printer settings is unchanged. A caller that
hashed a namespaced map, or a value long or deep enough to hit a bound
limit, under other bindings now gets the digest every other context
already got. A digest such a caller stored from an earlier run would not
match a recomputation.

## Related Issues/PRs

Found in review of #2744 (A3 of #2435), whose admission hashes and wire
encoding go through `canonical-edn`.

## Checklist

- [x] Same value, same EDN and digest, whatever the caller's printer
      bindings.
- [x] Every new test row fails against the old code.
