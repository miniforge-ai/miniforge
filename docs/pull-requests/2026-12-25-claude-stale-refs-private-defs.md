<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): removing a private def is not a stale reference

## Overview

The `:stale-references` gate denies a change that removes a name a
non-test producer defs while a file outside the change still holds that
name: a file that imports the producer's namespace family, is not a test
and is not in the producer's component.

A private var has no reader outside its own file. Clojure refuses
`other.ns/private-name` at compile time, so no other file can call it by
name. The gate still counted a private def's name as produced, and when a
change removed it, any importer that held the same name for its own reasons
was listed as a stale reference.

`produced/tokens` now leaves out the names a content defs privately: a
`defn-`'s name, and the name a `def`, `defn`, `defmacro` or `defmulti`
gives `:private` metadata, written `^:private` or in a metadata map.
A new layer-0 function, `private-name`, reads that from one form, and
`tokens` collects it over every form the content holds, reader
conditionals included. Public def names and keywords are produced as
before.

## Motivation

In a dogfood run, a task removed a `^:private` default from
`components/llm/.../llm/progress_monitor.clj`. The gate denied the change
and listed `components/agent/.../agent/meta/progress_monitor.clj`, which
imports the `ai.miniforge.llm` family and defs its own var of that name.
That file never referred to the llm var, and could not have. The denial
told the agent its change had left a stale reference, and in the next round
the agent renamed the agent component's var. The same round also had a true
lint denial, so this denial did not cost a round on its own.

## Changes in Detail

| File | Change |
|------|--------|
| `gate/stale_references/produced.clj` | New `private-name`: the name a form defs privately, as a string, or nil. `tokens` drops those names from its def-name candidates. Docstring and rich comment updated. |
| `gate/stale_references/check.clj` | Namespace docstring says the gate denies a removed public name. |
| `gate/stale_references_produced_test.clj` | `private-def-names-are-not-produced`: `defn-`, `^:private` after other metadata, a map holding `:private true`, `defn ^:private` and a `defn-` inside a reader conditional are not produced; a public `defn` beside them is. |
| `gate/stale_references_test.clj` | `check-removed-retry-cap` builds the run's shape: `family-importer`, in another component, defs its own var of the removed name. `check-passes-a-removed-private-def`: a private def's removal passes, written either way; the same removal of a public def is denied and lists the importer. |

Edge cases:

- A change that makes a public def private still leaves its name in the
  file, so it was never counted as a removal and is not now.
- A non-test file that reaches a private var through a var quote
  (`#'other.ns/private-name`) is no longer listed when the var is removed.
  Loading that file then fails at compile time, as it does for any var that
  does not exist. Tests, which use var quotes most, were already outside the
  gate's consumer search.
- The private names are collected per file, so a name one reader
  conditional branch defs privately is left out even where another branch
  defs it publicly (`#?(:clj (defn- f []) :cljs (defn f []))`).
- `defonce` is not among the def forms `stale/def-name-pattern` reads, so
  its name was never a candidate.
- `stale/def-name-pattern` misreads a metadata map whose first value is a
  symbol or boolean: in `(def ^{:private true} cap 3)` it reads the name as
  `true`, so `cap` is not a candidate, on main or here. A map it reads
  whole, such as `^{:stratum 0 :private true}`, is handled. Correcting the
  pattern makes more public defs candidates, so it is left to its own
  change.

## Testing Plan

- The two new tests cover the cases in the table. On main's `produced.clj`,
  all four assertions of `private-def-names-are-not-produced` fail, and so
  do both private-def assertions of `check-passes-a-removed-private-def`;
  its public-def assertion passes there, as it should.
- The removal from the dogfood run, checked against its commits: the round
  removed only the `^:private` var; the public `default-max-total-ms` in
  `stream_exec.clj` stayed. With this change, the gate would not have listed
  the agent component's file.
- All 31 gate test namespaces: 378 tests, 1611 assertions, 0 failures.

## Deployment Plan

None. The change applies to the next implement round that runs the gate.

## Related Issues/PRs

- Follows the split that has removed def'd names deny and removed keywords
  warn.

## Checklist

- [x] Apache 2.0 headers unchanged on edited sources
- [x] Stratum labels pass `bb lint:stratum-files`, which leaves the changed files unchanged
- [x] clj-kondo clean on changed files
- [x] Gate brick tests pass
