<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(content-hash): a caller's printer bindings no longer reach the digest

## Overview

`canonical-edn` returned `(pr-str (->canonical x))`, and `content-hash` is the SHA-256 of that text. Neither bound the
printer, so the caller's bindings reached the hashed text. Under `*print-length*` 1, `[:tag {:a 1}]` and
`[:tag {:a 2}]` both printed `[:tag ...]` and shared one digest. Copilot found this through the reference identity
adapter in PR #2755, whose per-tenant policy revision is a `content-hash`.

This PR pins `*print-length*`, `*print-level*`, `*print-meta*`, `*print-dup*` and `*print-readably*` to their root
values in `canonical-edn` and in the `canonical-compare` fallback. It does not pin `*print-namespace-maps*`: processes
already compute stored digests under both values, so either pin would move some of them. That choice is left to the
operator; the evidence is below.

API surface: signatures unchanged. Output changes only for a caller that had bound one of the five vars away from its
root value.

## Layer

Component `content-hash` only. Base branch: `main`.

## Motivation

Some digests are stored and recomputed later: opsv's `:pr/payload-hash` and `:pr/governance-hash`, evidence-bundle and
knowledge-pack digests, and the planned job API request hash. A digest that follows the caller's printer settings can
merge two distinct values, or fail to match its own recomputation.

## Changes in Detail

1. Commit 1 moves `canonical-edn`, `content-hash` and `sha256-hex` unchanged from `core` to a new namespace,
   `ai.miniforge.content-hash.digest`. `core` used five layers; SL003 allows three, so the pre-commit stratum gate
   blocked any change to it. `core` now has three layers and `digest` two. `->canonical` becomes public so `digest`
   can call it. The interface calls `digest`.
2. Commit 2 adds `core/pinned-pr-str`: `pr-str` under a `binding` of the five vars to nil, nil, false, false and true.
   `digest/canonical-edn` prints through it. So does the `canonical-compare` fallback, which orders values that are
   not `Comparable`, such as map keys that are maps, by printed text. Unpinned, two such keys that print alike when
   truncated compared equal, and the sorted map kept one of them.
3. New test namespace `printer-bindings-test`:
   1. One value gives the same `canonical-edn` and digest under each of `*print-length*` 1, `*print-level*` 1,
      `*print-meta*` true, `*print-dup*` true and `*print-readably*` nil. The value carries a string, a collection
      longer than one, nesting deeper than one, and a symbol with metadata. Each case also asserts that the binding
      does change plain `pr-str`.
   2. Under `*print-length*` 1, two vectors and two maps that differ only past the first element get distinct digests.
   3. A map keyed by `{:a 1 :b 2}` and `{:a 1 :b 3}` gets the same digest under `*print-length*` 1 as without it.

## The `*print-namespace-maps*` finding

The value `{:a/x 1 :a/y 2}` prints as `#:a{:x 1, :y 2}` (digest `25a105f1...2009`) when the var is true, and
as `{:a/x 1, :a/y 2}` (digest `5343b850...b217`) when it is false. Each launch mode was measured on its calling
thread, in a `future`, and in a new `java.lang.Thread`:

1. babashka 1.12.217, as `bb -e`, `bb -m`, a `bb` script, and a `clojure.test` run under `bb`: true on all three
   threads.
2. Clojure 1.12.0 through clojure.main, as `clojure -M -e`, `clojure -M script.clj`, `clojure -M -m`, a
   `clojure.test` run under `clojure -M -e`, `java -cp ... clojure.main -m` and
   `java -cp ... clojure.main script.clj`: true on the calling thread and in the `future`, false in the new
   thread. The root value is false. In the 1.12.0 source, clojure.main's `with-bindings` binds it true around
   `-e`, scripts, `-m` and the REPL, and a `future` conveys that binding.
3. `poly test` (`clojure -M:poly test brick:content-hash project:qual`): true on the calling thread and in the
   `future`, false in the new thread.
4. A gen-class `-main` run as `java -cp ... probe.genmain`, with no clojure.main: false on all three threads.

Stored digests, by the mode that computes them, as far as traced:

1. The shipped `mf` CLI runs as `bb --jar miniforge.jar -m ai.miniforge.cli.main` (`tasks/install.clj`,
   `release.yml`). Its project includes phase-opsv, opsv-actuation, evidence-bundle and knowledge-pack, so their
   digests are computed with true. The opsv provider payload behind `:pr/payload-hash` has only `:pr/*` keys, so it
   prints as `#:pr{...}`.
2. agent-environment's lease request digests and ledger keys go through `ledger.printing/plain-content-hash`, which
   binds the var false. qualification's `run-gate!` binds it false around its fixture, config and build hashes. These
   are false in every mode.
3. The TUI launcher runs `java ... clojure.main -m ai.miniforge.cli.main tui`: true on the main thread and in futures,
   false on threads the JVM starts directly. Whether those threads compute digests was not traced.
4. `mf etl` shells out to `clojure -M:dev -m ai.miniforge.etl.main`: true. The data-foundry uberjar alias names the
   gen-class `ai.miniforge.etl.main`; run with `java -jar`, it would see false. That uberjar is not shipped yet.
5. The test runners (`poly test`, and `clojure -M:... -e` for the smoke and development sets) see true on the test
   thread.

So a cross-mode mismatch already exists: a digest stored under one value does not match a recomputation under the
other. Pinning true would move the agent-environment and qualification digests. Pinning false would move every digest
`mf` stored over a value that contains a map whose keys are all qualified with one namespace. Choosing the canonical
form is the operator's decision.

## Testing Plan

1. content-hash's 8 test namespaces: 47 tests, 113 assertions, 0 failures.
2. Mutants, run in one JVM with `load-string` over the namespace source. Each fails at least one test:
   1. Each of the five pinned bindings removed in turn.
   2. `canonical-edn` printing with bare `pr-str`.
   3. The `canonical-compare` fallback printing with bare `pr-str`.
3. Commit 1 is behavior-neutral: the 7 pre-existing test namespaces pass (44 tests, 95 assertions), and
   `canonical-edn` and `content-hash` give the same text and digest as `origin/main` for eight sample values.
4. Every test namespace of the 13 components that require `ai.miniforge.content-hash.interface`, plus content-hash's
   own, in one `clojure -M:dev:test` run: 233 namespaces, 1320 tests, 7385 assertions, 0 failures, 0 errors.
5. Under default bindings, `canonical-edn` and `content-hash` give the same text and digest as `origin/main` for the
   eight sample values after commit 2 as well.
6. The new test namespace and the determinism tests also pass under babashka.
7. stratum-lint and clj-kondo are clean on the changed files.

## Deployment Plan

None. A process with default printer bindings computes the same digests as before.

## Related Issues/PRs

1. PR #2755: the reference identity adapter where Copilot found this.

## Checklist

- [x] Five printer vars pinned in `canonical-edn` and the `canonical-compare` fallback
- [x] Mutants checked
- [x] `*print-namespace-maps*` finding recorded with evidence
- [ ] Operator decision on `*print-namespace-maps*`
- [ ] Copilot review addressed
