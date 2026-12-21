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
and 70b, including keys no keyword literal names, such as `:status` in
`{:keys [status]}`. Def'd names count as before.

| Counted (produced) | Not counted (read or passed on) |
|---|---|
| keys and values of a map literal, a namespaced one's (`#:ns{:a 1}`) as `:ns/a` | a keyword invoked, `(:k x)` |
| keywords given to `assoc`, `assoc-in`, `update` or `update-in`, also when the call passes one (`(swap! a assoc :k v)`) | a keyword passed to any other function: `(get x :k)`, `get-in` paths, `(throw-anomaly! :anomalies/fault ...)` |
| keywords in a `def` or `defonce` value (a set, a vector, a schema, quoted data such as `'[:pending :done]`) | a `let`, `loop` or `for` binding's destructuring, and a destructuring default (`:or {severity :error}`) |
| a branch value written as any of the above: `{:status (if ok? :pending :done)}`, a `cond`, `case` or `when` result | a branch's test, a `case` or `condp` test constant, `:else`, a `condp` `test :>> f` clause |
| a tagged literal's payload written as any of the above (`#my/config {:mode :fast}`) | a fn's name, docstring and attr map (`{:private true}`, `{:malli/schema ...}`) |
| keys a `defn`, `defn-`, `fn`, `defmacro` or `defmethod` destructures from its arguments (`{x :k}`, `:keys [:k]`, `:keys [k]`, `:ns/keys [k]`) | the keys of a condition map (`{:pre [...]}` ahead of a body); its conditions are read |
| a `defmethod` dispatch value | the `ns` form, comparisons |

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
   (new). `tokens` gives a producer's def'd names, of the candidate tokens
   its code holds, and every keyword `form-keywords` finds in produced
   positions, whether or not a keyword literal names it: `{:keys [status]}`
   produces `:status`, `#:run{:kind :batch}` produces `:run/kind`. An
   auto-resolved keyword (`::k`) is left out: the read leaves its
   namespace unresolved, so the token would match no text. It reads the
   content as each platform does (`platform`, item 2), and the keywords
   produced on any platform count. When edamame cannot read the content,
   every candidate token counts, as before. `names` gives every keyword a
   content names, read or written: each keyword its forms hold, in every
   branch as written and as each platform reads them, and each key a map
   in them destructures, wherever the map stands. A `:keys` vector a
   reader conditional chooses (`{:keys #?(:clj [status] :cljs [state])}`)
   or fills (`{:keys [#?(:clj status :cljs state)]}`) thus names its keys.
2. `components/gate/src/ai/miniforge/gate/stale_references/platform.clj`
   (new). `read-forms` reads the content with edamame (already a gate
   dependency, used by `edited-forms`): every syntax, reader conditionals
   kept, aliases and tagged literals unresolved but kept distinct, so
   `#{::a/k ::b/k}` and `#{#inst "2026-01-01" "2026-01-01"}` each read as
   two elements. Content edamame cannot read gives nil: any ex-info its
   parsers throw for syntax, and any exception a literal throws (`#"["`,
   `2r102`, `1/0`, `#14`). `platform-forms` resolves the reader conditionals once
   for each set of the features they name (`:default` aside): each
   conditional becomes the branch that set picks, and a `#?@` list or
   vector branch is spliced in. A conditional signature, spliced arities
   and spliced `cond` or `case` clauses are thus read where they stand,
   and no feature keyword is produced. edamame's own `:read-cond :allow`
   is not used: a conditional that names none of the features, inside a
   branch the read skips, makes it take the next form as that branch.
   These first lived in `produced.clj`; resolving them for `names` too
   would have given it a fourth stratum, so they moved here unchanged
   (one commit), and `platform-forms` was added after.
3. `components/gate/src/ai/miniforge/gate/stale_references/positions.clj`
   (new). `children` pairs each sub-form of a form with whether it is
   written, and `param-keywords-of` gives the keys a fn form destructures;
   `form-keywords` walks the form with them. A branch (`if`, `when`,
   `cond`, `case`, `condp`, `let` and the like) keeps its own position for
   its values and reads its tests, a `condp` `test :>> f` clause whole;
   quoted data and a tagged literal's payload are walked as the literal
   collections they are. A fn form's
   name, docstring and attr map are metadata and are not walked; a
   condition map ahead of a body gives its conditions, read.
4. `stale_references.clj`: `removed-tokens` takes the tokens each
   before-content produces through `produced/tokens`, with the tokens of
   its code (`code-text`) as candidates; `produced/tokens` reads the
   content itself. Blanked strings would make `#{"clj" "cljs"}` a set with
   a duplicate, which edamame refuses, and every token would count again.
   A token is removed when no after-content names it, read or written: as
   a whole token in its code, or through `produced/names`. So an unchanged
   `{:keys [status]}` does not remove `:status`, nor does moving it from a
   fn's parameters into a `let`. `check.clj` passes each
   producer's before- and after-content to `removed-per-file`, and
   `removed-tokens` blanks the after-content's prose itself.
5. The `stale-references` and `stale-references.check` namespace docstrings
   say a producer's removed keywords are the produced ones.

A map written as data (in a `def` value, a map, a key writer's arguments,
a branch of any) is data, whatever its keys. Elsewhere a map destructures
when every entry is a binding entry, as Clojure requires of a destructuring
map: a symbol, map or vector key, a `:keys`, `:strs` or `:syms` vector,
`:as` a symbol, or `:or` a map of symbols. A map with any other key, such
as a returned `{:success? true data-key data}`, is data. A destructuring
map produces nothing outside a fn's parameters, where the keys it names
count as the fn's API.

A file naming k features is resolved 2^k times. The repository's files
name at most two (`:clj` with `:cljs` or `:bb`), so at most four
resolutions each.

What the gate no longer counts that it did: keywords in the positions in the
right-hand column above. Known gaps, each counted before:

- A map built inside a syntax-quote, which edamame expands into calls.
- A keyword a `defmulti` dispatch function reads: every `defmulti` in the
  repository dispatches through a `fn`, so its keys are reads.
- A map whose every entry looks like destructuring, passed to a function
  or returned (`(f {id :pending})`), reads as destructuring. Written as
  data it counts. In the repository's sources one such map holds keywords,
  keyed by a vector of keywords, in `reliability/degradation.clj`.
- A keyword a fn returns outside a map, vector or set, bare or as a
  branch value: `(defn kind [x] (if x :a :b))`. Counting a fn's return
  position would add 856 tokens in 204 files (156 of them under `src/`).
- A `case` or `condp` test constant, which is compared, not written, even
  where a fn dispatches on its argument as a `defmethod` does on its
  dispatch value (which counts). The repository's sources hold 358 `case`
  forms.

What the gate counts that it did not: a key no keyword literal names,
destructured by symbol (`{:keys [status]}`, `{:keys [run/id]}`) or written
in a namespaced map (`#:ns{:a 1}`). When a change leaves the producer
unreadable, such a key counts as removed: the gate cannot tell whether the
producer still produces it. The `survives-in` hint lists only the changed
files whose code names a token, not one that destructures it by symbol.

## Testing Plan

1. `stale_references_produced_test.clj` (new): written keywords (map
   literal, `assoc` and `update` through threading, `swap!` passing
   `assoc`, a `def`'s set, multi-arity, each platform's reader-conditional
   branch but not its feature keywords, quoted vectors and lists, `if`, `cond`
   and `case` values in a map and as an `assoc` key, a `condp` value after
   a `test :>> f` clause, written maps whose entries look like
   destructuring, a tagged literal's map or list payload, a map that is a
   fn's whole body, a returned map with a symbol key beside other keys;
   a conditional signature's API and result keys,
   conditional and spliced arities, spliced `cond` and `case` clauses,
   nested conditionals, a `#?@` branch that is no list, read as one form),
   API keywords (destructured parameters, `:keys` symbols and namespaced
   `:keys` with no keyword literal naming their keys, a `defmethod`
   dispatch value, a `:keys` vector holding a string and a number,
   parameters in reader-conditional branches), a namespaced map's keys,
   auto-resolved keys (not produced), `produced/names` of keys
   destructured in a `let`, behind a reader conditional and in a `:keys`
   vector a reader conditional chooses or fills, and of unreadable
   content,
   unreadable content of each kind (an unclosed form, a bad escape, a
   regex, a radix number, `1/0`, `#14`) through `tokens`, `names` and
   `removed-tokens`,
   read keywords (finding 83's read, a `get-in` path, a `let`
   destructuring, a constructor argument, an `ns` form with an attr map,
   a branch passed to `get`, a `case` test constant, quoted data passed to
   `contains?`, a tagged list passed to `contains?`, a fn's attr map, a
   condition map), unreadable content, `removed-tokens` on 83's shape,
   beside sets distinct only by alias or by tag, on a rename, and on
   renames behind reader conditionals (a signature key and a result key,
   a spliced `case` value, and a spliced `case` test constant, which is
   not removed), on a renamed destructured key, on unchanged ones (among
   them `:keys` vectors a reader conditional chooses or fills) and on one
   moved from a fn's parameters into a `let`, and
   the gate end to end against a temp git repo whose producer holds a set
   of strings: on 83's shape, on a renamed destructured key an importer
   still passes, and on a fn added beside an unchanged destructured key.
2. With `removed-tokens` counting every token again, the end-to-end test
   fails with finding 83's denial (`:data`, listing the importer that
   builds `{:data ...}`), and `removed-tokens` on 83's shape fails. Both
   also fail when `removed-tokens` parses the blanked code instead of the
   content. On the previous head (211fc018c), six of the new assertions
   fail: the produced keys of `{:keys [status]}`, of
   `{:keys [run/id] :run/keys [kind]}` and of `#:run{:kind :batch}`,
   `removed-tokens` on the renamed destructured key, and the gate's two
   assertions on that rename. On the commit that moves the reading into
   `platform` (638557038), four fail: `removed-tokens` reports `:status`
   and `:state` removed from each unchanged `:keys` vector a reader
   conditional chooses or fills, and `names` of each lacks them. On the
   next commit (a0da86b2e), six fail: `1/0` and `#14` throw out of
   `tokens`, `names` and `removed-tokens`, which the gate reports as a
   `:check-error` denial.
3. Each rule has a mutant its tests fail, 59 in all: no quote rule,
   quoted lists left as calls, quoted data always written; no branch
   rule, branch values read, branch values always written, branch tests
   written, `cond`, `case` and `condp` clauses not split into tests and
   values, a `condp` `:>>` clause split as a pair, a trailing default
   value dropped; a fn's name, docstring and attr map walked, a condition
   map's keys written; a written map with
   destructuring-like entries read as destructuring, a map read as
   destructuring when any entry looks so, no destructuring skip, a map's entries read where the map is; `:keys` symbols,
   the
   `:ns/keys` namespace or the non-symbol guard dropped; no key-writer
   split, no parameter keys, no `defmethod` value, no `def` value, every
   keyword produced, no `ns` skip, aliases or tags collapsed by the read,
   a tagged literal's payload skipped, left as calls or always written;
   reader conditionals left unresolved, feature sets of one feature only,
   nested conditionals' features not collected, `:default` never chosen,
   the last named branch chosen, `#?@` not spliced, a `#?@` branch that is
   no list spliced, nested collections not resolved, a resolved map,
   list or tagged literal rebuilt as another kind, a map's values
   dropped; an unreadable file counting no token, and the blanked-code
   parse of item 2; keys no keyword literal names dropped, auto-resolved
   keys kept, `tokens` reading the forms as written rather than as each
   platform reads them, `names` skipping destructured keys or reader
   conditionals, reading only the forms as written or only as each
   platform reads them,
   the after-content's names ignored or narrowed to the keywords it
   produces, its prose counted, its blanked code parsed, `check.clj`
   passing the after-content's blanked code, and the read's ex-info catch
   dropped or narrowed to edamame's own errors, or its exception catch
   dropped.
4. Over all 4775 `.clj`, `.cljc`, `.cljs` and `.edn` files in the
   repository, `produced/tokens` throws on none; the slowest file takes
   28 ms. Against 211fc018c it differs only by keywords the candidate
   tokens lack: 1268 tokens in 456 of the 4105 Clojure files (1078 tokens
   in 356 non-test files, 137 of them namespaced). Of the 1268, 97 are
   written in the code in a form the keyword pattern does not match
   (`:*`, `:<=`, `:_id`, `:7d`); the rest no keyword literal names. On
   every one of the 4105 files, `removed-tokens` of unchanged content
   removes nothing. Replaying the 143 first-parent commits on `main` the
   clone holds, two changed producers report a token 211fc018c missed,
   each a real removed API key: `:trend` from `stat-card`'s options
   (0a11ce35a) and `:prior-conflicted-paths` from
   `curate :merge-resolution`'s (e162884f9). In the second it pushes
   `llm-enrichment-fields` past the 24-token cap.
5. Every gate test namespace: 314 tests, 1213 assertions, 0 failures. The
   existing stale-references tests pass unchanged, the trap-bench rename
   among them.
6. `clj-kondo --lint` and stratum lint on the changed Clojure files: clean.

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
