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

Outside its own file, a private var is reachable only through a var quote
(`#'other.ns/private-name`). Clojure refuses `other.ns/private-name` at
compile time, so no other file can call it by name. The gate still counted
a private def's name as produced, and when a change removed it, any
importer that held the same name for its own reasons was listed as a stale
reference.

`produced/tokens` now leaves out the names a content defs only privately.
A def counts as private when its `:private`, in the metadata Clojure gives
the var, is the literal `true`. Clojure starts from the name's metadata (`^:private`), adds
`:private true` for a `defn-`, then merges over it the attr maps a `defn`,
`defn-`, `defmacro` or `defmulti` writes: the one after an optional
docstring, and for a `defn`, `defn-` or `defmacro` with a list of arities,
one after them. So `{:private false}` in an attr map makes the var public
again. Clojure then evaluates the merged metadata, and the gate does not
run the producer's code, so any other `:private` value counts as public.
Two new functions do the reading. `def-visibility` (layer 0) gives
one form's name and whether it is private, following that merge.
`private-names` (layer 1) collects the private names over the content as
each platform reads it, so a reader conditional in a form or an attr map
is resolved first; one in the name's metadata is not, and counts as
public. A name the content also defs publicly is left out and
stays produced. `tokens` moves to layer 2. Public def names and keywords
are produced as before.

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
| `gate/stale_references/produced.clj` | New `def-visibility`: a def form's name, as a string, and whether the var's merged `:private` is the literal `true`, or nil for any other form. New `private-names`: the names each platform's read defs only privately. `tokens` reads the platform forms once, for keywords and for `private-names`, and drops those names from its def-name candidates. Docstrings and rich comment updated. |
| `gate/stale_references/check.clj` | Namespace docstring says the gate denies a removed public name. |
| `gate/stale_references_produced_test.clj` | `private-def-names-are-not-produced`. Not produced: `defn-`, `^:private` after other metadata, a metadata map holding `:private true`, `defn ^:private`, an attr map holding `:private true` (after a docstring or after a list of arities), an attr map whose `:private` is a reader conditional every platform reads as true, and a `defn-` inside a reader conditional. Produced: a public `defn` beside them, an attr map's `:private false` over `^:private` or over a `defn-`, a `:private` some platform reads as false, a `:private` written as an expression (`(identity false)` or `(identity true)`) or as a reader conditional in the name's metadata, a single-arity fn whose body is a map holding `:private true`, a name another branch defs publicly, a public def beside a quoted private def form, and a `def` whose value is a map holding `:private`. In `read-keywords-are-not-produced`, the attr-map example becomes `{:no-doc true}`, since `{:private true}` now makes the fn private. |
| `gate/stale_references_test.clj` | `check-removed-retry-cap` takes the removed def form and builds the run's shape: `family-importer`, in another component, defs its own var of the removed name. `check-passes-a-removed-private-def`: removing a def made private by name metadata, a leading attr map or a trailing one passes. Removing a public def is denied and lists the importer, and so is removing a def whose attr map overrides `^:private` with `:private false`, or whose `:private` is an expression. |

Edge cases:

- A change that makes a public def private still leaves its name in the
  file, so it was never counted as a removal and is not now.
- A non-test file that reaches a private var through a var quote
  (`#'other.ns/private-name`) is no longer listed when the var is removed.
  Loading that file then fails at compile time, as it does for any var that
  does not exist. Tests, which use var quotes most, were already outside the
  gate's consumer search. Of the 206 files in this repository that hold a
  var quote of another namespace's var, 202 are tests. Of the other 4, three
  write it only in a docstring and one quotes a public var.
- A name the content defs privately in one place and publicly in another
  stays produced: in two reader-conditional branches
  (`#?(:clj (defn- f []) :cljs (defn f []))`), or a public def beside a
  quoted private def form (`'(defn- f [])`).
- A `:private` reader conditional makes a name private only when every
  platform reads it as true. With no `:default`, a platform that names
  none of its features reads no value, so the var is public there and the
  name stays produced.
- A `:private` written as an expression, such as `(identity true)`, or as
  a reader conditional in the name's metadata counts as public, whatever
  Clojure evaluates it to. The name stays produced and its removal is
  checked, as on main. A var such a value makes private can still have its
  removal listed.
- A private def form that appears only in quoted data is not produced
  either. The file has no var of that name, so no other file can read one.
- A plain `def` takes no attr map. In `(def cap {:private true})` the map
  is the value, so `cap` stays public. A single-arity fn's final map is its
  body, not metadata, as in Clojure: `(defn f [] {:private true})` is public.
- Visibility is read only from `def`, `defn`, `defn-`, `defmacro` and
  `defmulti` forms. A var made private some other way (`alter-meta!`, or a
  third-party def macro) is still counted as produced, as on main.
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
  every private-def assertion fails: eight in
  `private-def-names-are-not-produced` and four in
  `check-passes-a-removed-private-def`. Every public-def assertion passes
  there, as it should.
- Each case's expected visibility matches Clojure's own: loading the
  forms and reading `(:private (meta v))` gives public for
  `(defn ^:private a {:private false} [] 1)`, `(defn- b {:private false} [] 1)`
  and `(defn f [] {:private true})`, and private for a trailing attr map
  on a `defn` or `defmacro` with a list of arities and for a `defmulti`
  attr map. Clojure evaluates the metadata: `(defn ^{:private (identity false)} a [] 1)`,
  `(defn b {:private (identity false)} [] 1)`, `(def ^{:private (identity false)} c 1)`
  and `(defn ^{:stratum 0 :private #?(:clj false :default false)} e [] 1)`,
  read with `:read-cond :allow`, are public; `(defn d {:private (identity true)} [] 1)`
  and `(defn ^{:private #?(:clj true :default true)} f [] 1)` are private, and
  count as public here.
- On the first revision of this PR's `produced.clj`, the assertions for
  attr maps, for a name another branch defs publicly, and for a quoted
  private def form fail. On the second, seven fail: the attr map's
  `:private false` override (two forms, and its removal), the trailing
  attr map (and its removal), and both `:private` reader conditionals with
  a platform that reads false. On the third, five fail: the name stays
  produced for a `:private` reader conditional in the name's metadata, for
  `(identity false)` in a `defn` attr map and in a `def` name's metadata, and
  for `(identity true)`, and the removal of
  `(def ^{:private (identity false)} retry-cap 3)` is denied. All pass with
  this revision.
- The removal from the dogfood run, checked against its commits: the round
  removed only the `^:private` var; the public `default-max-total-ms` in
  `stream_exec.clj` stayed. With this change, the gate would not have listed
  the agent component's file.
- All 31 gate test namespaces: 378 tests, 1631 assertions, 0 failures.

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
