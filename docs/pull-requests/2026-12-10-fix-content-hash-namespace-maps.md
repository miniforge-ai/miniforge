<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(content-hash): pin *print-namespace-maps* to true

## Overview

`content-hash` now prints with `*print-namespace-maps*` pinned to true, so a map whose keys all share one namespace
always prints `#:pr{:base "main", ...}`, whatever the calling thread has bound. A new function,
`content-hash-flat-maps`, prints the same canonical form with the var pinned false; agent-environment's ledger uses it
to keep the request digests it has already stored. No digest that this repository stores and later checks moves,
apart from those computed on threads that saw false; see "Compatibility".

API surface: `content-hash-flat-maps` is new in `ai.miniforge.content-hash.interface`. `content-hash` and
`canonical-edn` keep their signatures; their output changes only where the caller's thread saw false.

## Motivation

PR #2760 pinned five printer vars in `content-hash` and left `*print-namespace-maps*` as an open decision. Under
true, a map whose keys all share one namespace prints `#:pr{:base "main", ...}`; under false it prints
`{:pr/base "main", ...}`. Babashka binds the var true on every thread, and clojure.main and the test runners bind it
true on the calling thread. A JVM thread started without conveyed bindings sees the root value, false. So one value
had two digests, chosen by the thread that computed it.

The operator decided on 2026-12-10 to pin it true. True is the form of every digest the shipped `mf` CLI has stored,
because `mf` runs under babashka. This branch first pinned false (commits `133671118` and `8ceece944`, kept in
history). The audit of that change, under "Why true" below, found digests stored by `mf` that false would have
stopped verifying.

Pinning true has its own cost: callers that bound the var false themselves now get a different digest. The re-audit
found one that stores its digest and checks it again later: agent-environment's ledger keeps a request digest in
every reservation. That is why `content-hash-flat-maps` exists.

## Layer

Components `content-hash` and `agent-environment` (its ledger printing). Base branch: `main`.

## Changes in Detail

1. `core/pinned-pr-str` takes `namespace-maps?` and pins `*print-namespace-maps*` to it, beside the other five vars.
   `canonical-compare` and `->canonical` pass the same flag on, so a map key that is itself a map sorts by the text
   that is printed. One printer serves both forms; nothing is copied.
2. `digest/canonical-edn` and `content-hash` pin true. `content-hash-flat-maps` pins false. Its interface docstring
   says it exists for digests already stored in that form, names agent-environment's ledger request digests
   (stored since PR #2540), and says new callers use `content-hash`. It is pinned the same way as `content-hash`,
   so it gives one digest whatever thread runs it.
3. agent-environment `ledger.printing/plain-content-hash` calls `content-hash-flat-maps`, and its docstring says why.
   `plain-printing` stays: `plain-pr-str` writes the ledger record bytes and the transfer key text, which do not go
   through content-hash, and removing it would let the calling thread change them.
4. Tests, listed under "Testing Plan".

## Why true: the round-1 audit

These callers were measured by running their suites with `canonical-edn` wrapped to compare, for every call, the
pinned text with the text printed under the other value. Each row that moves would have moved had this PR pinned
false, because `mf` stored these digests under true.

| Caller | Moves under false | Stored, then recomputed | What false would have broken |
| --- | --- | --- | --- |
| agent-worker `session/config-digest`, `admission/config-refusal` | yes | yes, binding | `config-digest-mismatch` |
| agent-worker `session/submission-identity` | no: a string | yes | none |
| artifact `publication-record/encode`, `decode` | no: a string | yes | none |
| artifact `publication-identity/content-digest` | no: vectors | no | none |
| evidence-bundle `collector/assemble-evidence-bundle` | yes | yes, `hash-errors` | bundle reported tampered |
| evidence-bundle `opsv-finalization-publication/sealed-bundle` | yes | yes, `hash-errors` | `:invalid-retained-seal` |
| evidence-bundle `edn-codec/encode` | yes | no | exported text form changes |
| knowledge `zettel.revision/compute-digest` | yes | yes, `update-zettel` | new revision id, trust reset |
| knowledge-pack `pack/compute-digest` | yes | yes, `verify` | `:pack/digest-mismatch` |
| opsv `core/experiment-pack-hash-impl` | yes | yes, preparation | `payloads-match?` fails |
| opsv-actuation `proposal/prepare-pr`, `governance/digest` | yes | yes, `content-bound?` | `ClaimedPr` record invalid |
| opsv-actuation `proposal/body` | yes | no | PR body text changes |
| opsv-provider-github `schema/content-bound?` | yes | check only | `AuthorizedPr` call invalid |
| phase-opsv `environment-comparison/pin`, `compare-observation` | yes | yes | `:contract-mismatch` |
| phase-opsv `kubernetes-preparation/correlated?`, `payloads-match?` | yes | yes, retained | preparation refused |
| phase-opsv `model/synthesized-output`, `verification-result/attach-verification` | yes | yes | policy hash moves |
| phase-opsv `verification-run/request-values` | yes | yes, preparation | `payloads-match?` fails |
| phase-opsv Kubernetes load and replica requests, bindings, recovery plans | no | yes | none |
| workbench-etl-adapter and workbench-orchestration-adapter hashes | not observed | exported | none seen |

The largest of these: every evidence bundle `mf` sealed holds `:evidence/outcome`, a map of `:outcome/*` keys.
Under false, `mf evidence list`, `show` and `export` would report each bundle under `~/.miniforge/evidence` as
tampered, as N6 section 2.14 requires for a hash mismatch.

## Re-audit: callers that bound the var false

The same wrapper, now comparing the pinned text with the text printed under false, and counting only calls whose
thread had the var bound false. In this repository only agent-environment's ledger printing and qualification's
`run-gate!` bind it false.

| Caller | Calls / moved | Stored, then recomputed | Outcome |
| --- | --- | --- | --- |
| agent-environment `lease/request-digest` | 367 / 367 | yes, see below | kept by `content-hash-flat-maps` |
| agent-environment `ledger.disk/key-name` | 2414 / 0 | ledger file names | scalar vectors; same in both forms |
| agent-environment `lease/namespace-name`, `transfer/key-order` | 244 / 0 | namespace names | same in both forms |
| qualification `verdict/plain-data?` | 19 / 19 | no | text only; reads back equal, verdict unchanged |
| qualification `run/assemble-report` | 20 / 0 | no | see below |
| qualification `build/deps-hash` | 5 / 0 | no | string keys |

Every other caller's thread saw true in these runs, so none of their digests moved: 1435 component tests and 372
phase-opsv integration tests.

The request digest. `lease/request-digest` hashes the request, a closed map of `:environment/*` keys, so every
request moves under true. Each reservation stores it as `:entry/request-digest`, in the record files of a
`file-ledger` or `journal-ledger` and in exported ledger bundles. It has been stored in the false form since
PR #2540 (2026-11-20). `lease/acquire-decision` compares it with every replayed acquire, and `reconcile-stale!` runs
the same decision on each stored request. Without `content-hash-flat-maps`, a reservation written before this
change would refuse its replay with `:anomalies.agent-environment/conflicting-request` instead of `:duplicate`, an
expired claim would be refused instead of reconciled, and `reconcile-stale!` would skip the entry. Its environment
would stay until removed by hand. In this repository only tests build a durable ledger, so no `mf` user holds one;
a consuming application that runs a durable ledger does.

The qualification hashes. `run-gate!` writes `:report/fixture-hash` and `:report/config-hash` into each report under
`target/qualification`, and nothing in this repository reads them back to compare. The test fixtures hold no
single-namespace map. A real scenario's fixtures could, and then its report hash differs from one written before
this change.

The explicit false bindings stay. `plain-printing` no longer wraps `plain-content-hash`, but still fixes the ledger
record bytes and the transfer key text. Qualification's binding no longer reaches its content hashes, but still
covers the report's other printing.

## Compatibility

Pinning true moves a digest only where it was computed on a JVM thread that does not convey bindings. These checks
show that no shipped code path stored a digest in that form. All data was read without writing.

Which threads convey the binding, measured with the caller binding the var true:

1. Babashka 1.12.217: every thread sees true, including a raw `Thread.`, an `ExecutorService`, a
   `ScheduledExecutorService` and a raw `Thread` started outside any binding.
2. JVM, Clojure 1.12.0 and core.async 1.6.681 (the versions in deps.edn): `future`, `pmap`, `send`, `send-off`,
   core.async `thread` and `go`, and `bound-fn` convey true. A raw `Thread.`, an `ExecutorService` and a
   `ScheduledExecutorService` see the root value, false.

What ships, and on which runtime:

1. `release.yml` publishes one artifact, `miniforge.jar`. Every launcher it writes (Linux, macOS, Windows `mf.cmd`,
   Homebrew) runs `bb --jar ... -m ai.miniforge.cli.main`. None of its 20 revisions launches with `java`, and every
   revision since 2026-04-14 uses `bb --jar`; the content-hash component was added on 2026-04-27. The kernel CLI is
   also built with `bb-uberjar`.
2. `miniforge-tui` runs on the JVM through clojure.main, but it is built and installed locally by `bb install:tui`;
   both app profiles set `:tui-package nil`. Its launcher hard-codes the `tui` command. The require closure of
   `tui-views` and `tui-engine` (524 namespaces) reaches none of evidence-bundle, opsv, opsv-actuation, phase-opsv,
   knowledge-pack, agent-worker or workflow, and reaches knowledge only through `policy-pack.loader`, which calls
   `make-pack-ref` and `validate-transitive-trust`; neither computes a zettel digest.
3. data-foundry runs `clojure -M -m ai.miniforge.etl.main`, through clojure.main; its uberjar alias is marked as not
   shipped. Its closure reaches the workbench-etl-adapter hashes, exported metadata over unqualified keys, and the
   artifact publication digests, which hash strings and vectors.
4. agent-environments has no main. Its stored request digests come from `content-hash-flat-maps`, pinned false on
   every thread.

So the evidence seal, OPSV seals, PR effects, comparison pins, knowledge packs, agent-worker config digest and zettel
revision ids were only computed by shipped code under babashka, in the true form.

Retained data on the operator machine where this branch was developed, every store under `~/.miniforge`:

| Store | Files | Verify on main | Verify on branch | Moved |
| --- | --- | --- | --- | --- |
| Evidence bundles, `~/.miniforge/evidence` | directory absent | 0 | 0 | 0 |
| Zettels, `~/.miniforge/knowledge` | empty | 0 | 0 | 0 |
| OPSV seals, preparations, recovery plans | none: `:opsv/artifact-directory` is set by tests only | 0 | 0 | 0 |
| Effect records, `~/.miniforge/effects` | 1615 merge and deploy records, none with a hash field | 0 | 0 | 0 |
| Knowledge packs, agent-worker bindings, agent-environment ledgers | none on disk | 0 | 0 | 0 |

A scan of every EDN file under `~/.miniforge`, in both printed forms, for a 64-hex value under any hash, digest or
revision-id key found one file: a workflow checkpoint holding `:evidence/source-hash` values, which no code in this
repository produces.

thesium-workflows depends on content-hash by `:local/root` into its own `miniforge` git submodule, pinned at
`78c37251` (2026-10-04), whose content-hash pins no printer var. It sees this change only when that pointer moves.
Its `inference-evidence` component has no caller outside its own component and tests in any local checkout, its tests
run under clojure.main on threads that see true, and no inference-evidence record exists under `~/.miniforge`. It is
not changed here.

What could still move: a digest stored by a deployment that ran these components on a JVM thread without conveyed
bindings, outside the shipped CLI. This repository contains no such path for the digests above.

## Testing Plan

1. content-hash `printer-bindings-test`:
   1. `namespaced-maps-hash-alike-under-either-binding`: a map of `:member/*` keys at top level, nested, and as a
      map key prints the `#:member{...}` form under both bindings, with equal digests. In the map-key case the
      lifted key sorts first, so the comparator's printing is covered too.
   2. `flat-maps-digest-prints-namespaced-maps-in-full`: for the same placements, `content-hash-flat-maps` equals
      the SHA-256 of the `{:member/own-runs ...}` text under both bindings, where that key sorts second.
2. agent-environment `stored-request-digest-test`:
   1. Golden: `request-digest` of a fixed, schema-valid request equals
      `3c3ebbe1577ae0ad06e2699691426ceec99ec975e36d94da606eac7189aaabcb` under either binding. That literal is what
      `origin/main` (b5a4308f3) computes, under babashka and the JVM, on the calling thread and on a new `Thread`.
   2. Replay: an entry holding that digest gives `:duplicate` when provisioned and `:reconcile` when its claim has
      expired.
3. Mutants, each killed under babashka and the JVM:
   1. The `*print-namespace-maps*` pin removed from `pinned-pr-str`: 12 failures under each.
   2. The `canonical-compare` fallback printing with bare `pr-str`: 4 failures under each.
   3. The `canonical-compare` fallback printing with the var pinned true whatever the flag: 1 failure under each,
      the flat map-key case.
   4. `plain-content-hash` calling `content-hash`: 4 failures under each, in both tests.
4. Suites:
   1. content-hash and the 14 components that call it, in one `clojure -M:dev:test` run: 204 namespaces, 1438
      tests, 8221 assertions, 0 failures.
   2. The agent-environments project tests under its `:integration` alias, including the cross-process file and
      journal ledger tests: 6 namespaces, 26 tests, 158 assertions, 0 failures.
   3. content-hash under babashka: 7 namespaces, 36 tests, 91 assertions, 0 failures.
      `instant-canonicalization-test` does not load under babashka on `main` either.
   4. `stored-request-digest-test` under babashka: 2 tests, 5 assertions, 0 failures.
   5. The 59 phase-opsv integration namespaces in projects/miniforge passed with the true pin, before the flat form
      was added: 372 tests, 9497 assertions, 0 failures.
5. The pre-commit hook passed on each commit: commit budget, poly check, clj-kondo, stratum-lint, smoke and GraalVM
   tests.

## Deployment Plan

No data migration. Digests `mf` stored under true keep verifying, and agent-environment's stored request digests
keep matching. "Compatibility" lists what was checked.

## Related Issues/PRs

1. PR #2760: pinned the other five printer vars and recorded this decision as open.
2. PR #2540: added the agent-environment request digests that `content-hash-flat-maps` keeps.
3. PR #2757: merged to main first and pinned the var true in `pinned-pr-str` alone, so on main the
   agent-environment ledger's `plain-content-hash` no longer prints the false form its stored request digests
   were computed in. Merging main kept this PR's `namespace-maps?` parameter and `content-hash-flat-maps`, which
   restore those digests, and #2757's golden test of the released CLI's digest, which still passes.
   A reservation written on main in that window holds the namespace-map digest, so `lease/acquire-decision`
   accepts either stored form (`same-request?`, through `printing/stored-content-hashes`) while `reserve` keeps
   writing the flat form. Replay tests cover both forms and a conflicting request in either form; a mutant that
   accepts only the flat form fails them.

## Checklist

- [x] `*print-namespace-maps*` pinned to true in `pinned-pr-str` and its comparator fallback
- [x] `content-hash-flat-maps` for the digests stored in the false form
- [x] Golden and replay tests, with mutants
- [x] Audit of every caller under both values
- [ ] Copilot review addressed
