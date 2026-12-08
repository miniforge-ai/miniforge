<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): stale-references counts the keywords a producer writes, not the ones it reads

## Overview

The :stale-references gate fails a change that removes a keyword from a
producer's code while a file outside the change still references it. It
counted every keyword the producer's code held. It now counts only the
keywords the producer produces, as agreed with the operator for findings 83
and 70b. Def'd names count as before.

| Counted (produced) | Not counted (read or passed on) |
|---|---|
| keys and values of a map literal | a keyword invoked, `(:k x)` |
| keywords given to `assoc`, `assoc-in`, `update` or `update-in`, also when the call passes one (`(swap! a assoc :k v)`) | a keyword passed to any other function: `(get x :k)`, `get-in` paths, `(throw-anomaly! :anomalies/fault ...)` |
| keywords in a `def` or `defonce` value (a set, a vector, a schema) | a `let`, `loop` or `for` binding's destructuring, and a destructuring default (`:or {severity :error}`) |
| keys a `defn`, `defn-`, `fn`, `defmacro` or `defmethod` destructures from its arguments (`{x :k}`, `:keys [:k]`) | `case` test values, comparisons |
| a `defmethod` dispatch value | the `ns` form |

## Motivation

Finding 83 (dogfood run 45, task 30): policy-verify asked
`dag_sub_workflow.clj` to stop reading another component's result directly.
The file's only use of `:data` was the read `(:branch (:data base-result))`.
Once it was gone, the gate listed eight files that import the producer's
family and build their own `:data` maps, such as `{:data (ex-data e)}`.
None read anything from `dag_sub_workflow.clj`. The only way to pass was to
put the read back, which policy-verify forbade. The task spent two implement
budgets on it and failed.

Finding 70b (run 45, task 10): the denial named `:anomalies/fault` and
`:anomaly/data`. At the run's base, agent `core.clj` names both only in a
docstring, so that denial came from prose, which
miniforge-ai/miniforge#2680 already excludes. Finding 70b was first
recorded as a removed `(response/make-anomaly :anomalies/fault ...)` call,
which was wrong about the form. This change also covers that form: a
keyword passed to another namespace's constructor is not counted.

The rename the gate exists for still fails: `ledger.clj` renaming its
result key `{:skipped 0}` to `{:torn-lines 0}` removes `:skipped`, and an
untested consumer that still reads it is listed (`check-fails-on-stale-consumer`).

## Changes in Detail

1. `components/gate/src/ai/miniforge/gate/stale_references/produced.clj`
   (new). `tokens` keeps, of a producer's tokens, its def'd names and the
   keywords `form-keywords` finds in produced positions. It reads the code
   with edamame (already a gate dependency, used by `edited-forms`): every
   syntax, every branch of a reader conditional walked (not its feature
   keywords), aliases and tagged literals unresolved. When edamame cannot read the code, every
   token counts, as before.
2. `stale_references.clj`: `removed-tokens` takes a before-content's tokens
   through `produced/tokens`. The after-content side is unchanged: a token
   still present anywhere in the producer's after-code, read or written, is
   not removed.
3. The `stale-references` and `stale-references.check` namespace docstrings
   say a producer's removed keywords are the produced ones.

A destructuring map is recognised by its entries: a symbol, map or vector
key, a `:keys`, `:strs` or `:syms` vector, `:as` a symbol, or `:or` a map
of symbols. Such a map produces nothing outside a fn's parameters, where its
keyword keys count as the fn's API.

What the gate no longer counts that it did: keywords in the positions in the
right-hand column above. Known gaps, each counted before:

- `#:ns{:a 1}` namespaced map literals: edamame reads `:ns/a`, the text
  holds `:a`, so the key is not matched. The repository has three.
- A map built inside a syntax-quote, which edamame expands into calls.
- A keyword a `defmulti` dispatch function reads: every `defmulti` in the
  repository dispatches through a `fn`, so its keys are reads.
- A data map with a symbol key, such as `{fixture-reader :verifier}`, reads
  as destructuring, so its keywords are not counted. Outside binding
  positions the repository's sources have one, in
  `deliberation_harness/turn.clj`.

## Testing Plan

1. `stale_references_produced_test.clj` (new): written keywords (map
   literal, `assoc` and `update` through threading, `swap!` passing
   `assoc`, a `def`'s set, multi-arity, every reader-conditional branch
   but not its feature keywords),
   API keywords (destructured parameters, a `defmethod` dispatch value),
   read keywords (finding 83's read, a `get-in` path, a `let`
   destructuring, a constructor argument, an `ns` form with an attr map),
   unreadable content, `removed-tokens` on 83's shape and on a rename, and
   the gate end to end on 83's shape against a temp git repo.
2. With `removed-tokens` counting every token again, the end-to-end test
   fails with finding 83's denial (`:data`, listing the importer that
   builds `{:data ...}`), and `removed-tokens` on 83's shape fails.
3. Each `form-keywords` rule has a mutant its tests fail: no key-writer
   split, key-writer arguments read as code, no destructuring skip, no
   parameter keys, no `defmethod` value, no `def` value, every keyword
   produced, no `ns` skip, no reader-conditional walk, a reader
   conditional's feature keywords produced, and an unreadable file
   counting no token.
4. Every gate test namespace: 311 tests, 1143 assertions, 0 failures. The
   existing stale-references tests pass unchanged, the trap-bench rename
   among them.
5. `clj-kondo --lint` and stratum lint on the changed Clojure files: clean.

## Deployment Plan

None. The gate keeps its keyword, messages and result shape; it denies
fewer changes.

## Related Issues/PRs

Findings 83 and 70b (dogfood run 45). Builds on the namespace split in
miniforge-ai/miniforge#2701, merged. Prose exclusion:
miniforge-ai/miniforge#2680.

Base branch: `main`.

## Checklist

- [x] Rename of a written key still fails the gate
- [x] Removed reads and arguments no longer fail it
- [x] Unreadable code keeps the previous behavior
- [x] Adversarial review and pinned-standards check
