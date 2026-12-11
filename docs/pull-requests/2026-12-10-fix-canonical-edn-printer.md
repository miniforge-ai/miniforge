<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(content-hash): pin the namespace-map form in canonical EDN

## Overview

`canonical-edn` printed a map whose keys share one namespace as
`#:ns{...}` or as `{:ns/k ...}`, depending on the calling thread's
`*print-namespace-maps*`. The same value could therefore give two digests.
`core/pinned-pr-str` now pins the var to true, the form the released CLI
has always printed.

## Motivation

PR #2760 pinned the other five printer vars inside `pinned-pr-str` and
left this one open, because digests are already stored under both values.
Its trace, by launch mode:

1. Babashka holds true on every thread. The released CLI runs under
   babashka, so every digest it stored over such a map uses `#:ns{...}`.
   That includes evidence bundles and the OPSV payload hash, whose payload
   has only `:pr/*` keys.
2. clojure.main and the test runners bind true on the calling thread and
   in futures. A thread the JVM starts without conveying bindings, and a
   gen-class main, see the root value false.
3. agent-environment's lease and ledger digests go through
   `ledger.printing/plain-content-hash`, which binds false. qualification's
   `run-gate!` binds false around its run.

Pinning false would move every digest the released CLI stored over such a
map. N6 §7 requires a recomputed hash that differs from
`:evidence/content-hash` to be reported as tampered, so a sealed bundle
restored on resume would fail. Pinning true moves the agent-environment
and qualification digests instead, which are newer. The operator chose
true.

## Changes in Detail

1. `core/pinned-pr-str` binds `*print-namespace-maps*` true beside the
   five vars #2760 pinned. The comparator's `pr-str` fallback prints
   through the same function, so map-key order follows the same form.
2. The docstrings of `pinned-pr-str`, `digest/canonical-edn` and
   `interface/canonical-edn` say which form is printed and why. The
   interface example shows `(canonical-edn {:a/x 1})` giving `#:a{:x 1}`.
3. This branch first bound six vars in the interface. #2760 reached main
   first and moved the pinning into `core`, so the merge takes main's
   interface and drops this branch's `printer_settings_test`, which
   duplicated #2760's `printer_bindings_test`.

## Testing Plan

1. `printer_bindings_test` gains
   `test-namespace-maps-print-as-the-released-cli-printed-them`. Under
   `*print-namespace-maps*` true and false, `{:a/y 2 :a/x 1}` gives
   `#:a{:x 1, :y 2}` and the digest `25a105f1...2009`, which the released
   code gives under babashka. A map with two namespaces stays
   `{:a/x 1, :b/y 2}`. Without the pin, the false row fails.
2. Cross-runtime check on one evidence-shaped value: the released code and
   this code under babashka, and this code on a JVM main thread and on a
   pool thread, all give `44dbd42d...eeef`. The released code on a JVM
   pool thread gave `5c7431d1...49d1`.
3. Every test namespace of the components that require
   `ai.miniforge.content-hash.interface`, plus content-hash's own, in one
   `clojure -M:dev:test` run.

## Deployment Plan

Digests change for maps whose keys share one namespace, computed where the
var was false: on JVM threads without conveyed bindings, in a gen-class
main, and through `ledger.printing/plain-content-hash` and qualification's
`run-gate!`. A ledger or qualification digest stored over such a map
before this change does not match a recomputation after it. Digests the
released CLI computed do not change. The ledger's `plain-printing`
bindings still govern its `plain-pr-str` text; around
`plain-content-hash` they no longer reach the digest.

In agent-environment, only `lease/request-digest` hashes a map: a
request, whose keys all share `:environment`. Ledger file names
(`disk/key-name`), namespace names and transfer keys hash vectors, so
they do not move. `acquire-decision` compares a replayed request's digest
with the entry's before anything else, so a ledger entry written before
this change and still live (provisioned, provisioning, releasing,
cleanup-uncertain) is refused as `conflicting-request` on replay,
reconcile included. Release, under its lease, does not compare the
digest. `agent-environments` ships in no release; it runs in CI, in the
opt-in kind and native cluster tasks, and in the pilot. Before running a
controller built after this change against a ledger kept from an earlier
build, release its live reservations or delete that test ledger.

## Related Issues/PRs

Follows #2760, which pinned the other printer vars and recorded the trace
above. Found in review of #2744 (A3 of the pipeline track), whose
admission hashes and wire encoding go through `canonical-edn`.

## Checklist

- [x] Same value, same EDN and digest, whatever the caller's printer
      bindings.
- [x] Digests the released CLI stored still verify.
- [x] The new test row fails without the pin.
