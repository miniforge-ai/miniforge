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

`produced/tokens` now leaves out the names a content defs only privately.
A def is private when it is a `defn-`, when its name carries `:private`
metadata (`^:private` or a metadata map), or when a `defn`, `defmacro` or
`defmulti` attr map holds `:private true`. Two new functions do the
reading. `def-visibility` (layer 0) gives one form's name and whether it is
private. `private-names` (layer 1) collects the private names over every
form the content holds, reader conditionals included, except a name the
content also defs publicly, which stays produced. `tokens` moves to
layer 2. Public def names and keywords are produced as before.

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
| `gate/stale_references/produced.clj` | New `def-visibility`: a def form's name, as a string, and whether it is private, or nil for any other form. New `private-names`: the names forms def only privately. `tokens` drops those names from its def-name candidates. Docstrings and rich comment updated. |
| `gate/stale_references/check.clj` | Namespace docstring says the gate denies a removed public name. |
| `gate/stale_references_produced_test.clj` | `private-def-names-are-not-produced`: these are not produced: `defn-`, `^:private` after other metadata, a metadata map holding `:private true`, `defn ^:private`, an attr map holding `:private true` (after a docstring or not) and a `defn-` inside a reader conditional. These are produced: a public `defn` beside them, a name another branch defs publicly, a public def beside a quoted private def form, and a `def` whose value is a map holding `:private`. In `read-keywords-are-not-produced`, the attr-map example becomes `{:no-doc true}`, since `{:private true}` now makes the fn private. |
| `gate/stale_references_test.clj` | `check-removed-retry-cap` takes the removed def form and builds the run's shape: `family-importer`, in another component, defs its own var of the removed name. `check-passes-a-removed-private-def`: removing a def made private by name metadata or by an attr map passes. The same removal of a public def is denied and lists the importer. |

Edge cases:

- A change that makes a public def private still leaves its name in the
  file, so it was never counted as a removal and is not now.
- A non-test file that reaches a private var through a var quote
  (`#'other.ns/private-name`) is no longer listed when the var is removed.
  Loading that file then fails at compile time, as it does for any var that
  does not exist. Tests, which use var quotes most, were already outside the
  gate's consumer search.
- A name the content defs privately in one place and publicly in another
  stays produced: in two reader-conditional branches
  (`#?(:clj (defn- f []) :cljs (defn f []))`), or a public def beside a
  quoted private def form (`'(defn- f [])`).
- A private def form that appears only in quoted data is not produced
  either. The file has no var of that name, so no other file can read one.
- A plain `def` takes no attr map. In `(def cap {:private true})` the map
  is the value, so `cap` stays public.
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
  every private-def assertion fails: six in
  `private-def-names-are-not-produced` and three in
  `check-passes-a-removed-private-def`. Every public-def assertion passes
  there, as it should.
- On the first revision of this PR's `produced.clj`, the assertions for
  attr maps, for a name another branch defs publicly, and for a quoted
  private def form fail. They pass with this revision.
- The removal from the dogfood run, checked against its commits: the round
  removed only the `^:private` var; the public `default-max-total-ms` in
  `stream_exec.clj` stayed. With this change, the gate would not have listed
  the agent component's file.
- All 31 gate test namespaces: 378 tests, 1617 assertions, 0 failures.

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
