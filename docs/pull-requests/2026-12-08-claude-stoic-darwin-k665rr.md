<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): a record's field edit leaves its unchanged methods out of scope

## Overview

Policy-pack scoping demotes an LLM-judge finding to a warning when its line
lies outside the change. `edited-forms/edited-lines` decides which lines
the change edits. In Clojure source every top-level form was one unit, and
a unit that holds an added line is edited whole. One added field on a
`defrecord` therefore put every method body of the record in scope.

An `ns`, `defrecord`, `deftype`, `extend-type` or `extend-protocol` form
now gives its head and each later element as units: a namespace's
docstring and each clause, a record's protocols and each method
implementation. The head and its parts are siblings, so a head edit (an
added field, a renamed record, retagged `^{:stratum n}` metadata) edits
the head alone. A method is judged when its own text changed. Every other
form, `defn` and `def` included, stays whole.

A part is matched only against the same parent in the base: the nth form
its opening symbol opens (the second `defrecord`, say). Outside `ns`, it is
also matched only within the protocol, interface or type it implements.
A method swapped between two records, or between two types of one
`extend-protocol`, is therefore edited.

The split only narrows: a line is edited only when the previous
whole-form reading edits it too.

## Motivation

Dogfood run 45 (spec `work/ariadne-run-identity-threading.spec.edn`, on
main fb266cc) added one field to
`(defrecord BaseAgent [id role capabilities config memory-id state] ...)`
in `components/agent/src/ai/miniforge/agent/core.clj`. Verify round 1
policy-verify then denied about ten items inside BaseAgent's unchanged
method bodies. The implementer refactored those methods, and round 2 denied
other inherited items in the same record plus side effects of the round-1
refactor. Each round spent a redirect (cap 5) on code the task never
touched.

Dogfood run 44 edited the `(:require ...)` clause of
`progress_detector/interface.clj`. The ns docstring came into scope, and
policy-review denied a docstring line after policy-verify had passed.

Replayed against the current files:

| Change | main edits | this change edits |
|--------|-----------|-------------------|
| field added to BaseAgent's header (line 218) | lines 218-318, the whole record | line 218 |
| require added to `progress_detector/interface.clj` | lines 19-70, the whole `ns` form | lines 60-70, the `:require` clause |

Run 45's `cond->` clause in `task-sub-opts` (a `defn`) still edits the
whole function. Function-level scope for a `defn` is intended.

## Changes in Detail

1. `edited_forms.clj`:
   1. New Layer 0 `split-forms`: the forms split, each mapped to `:head`,
      how many leading elements make up the head (`ns` 2, `defrecord` 3,
      `deftype` 3, `extend-type` 2, `extend-protocol` 2). All but `ns` are
      also `:grouped?`: each method belongs to the latest element before it
      that is not a list, as `clojure.core/parse-impls` groups them.
   2. New Layer 0 `kind-positions`: for each top-level form, its opening
      symbol and how many earlier forms that symbol opens.
   3. New Layer 0 `code-unit-bounds`: a top-level form whole, or, for a list
      opened by a symbol in the given table with elements after the head,
      the head (form start to the last head element's end) and each later
      element whole. The head and a whole form have no position, as every
      Clojure unit had before. A part's position is its form's
      `kind-positions` entry. In a grouped form, the part's one head is its
      protocol, interface or type marker. No head text from the form's own
      head enters a part's context.
   4. `unit-bounds` now serves EDN only. Its top arity drops the `data?`
      flag, and the recursive arity's flag is renamed `split?` for what it
      does.
   5. `form-spans` gains a 3-arity taking the split table; the 2-arity uses
      `split-forms`. Clojure parts take their positions from
      `kind-positions`.
   6. `edited-lines` gains a 5-arity taking the split table (main's body,
      re-indented). The 4-arity intersects the split reading with the
      reading where every form stays whole (table `{}`, which is main's
      computation). EDN files skip the intersection; their units are
      unchanged.
   7. `unmatched-forms`' docstring notes that a position now also tells
      two records' parts apart. The namespace, `unit-bounds`, `form-spans` and `edited-lines`
      docstrings state the new units.
2. `policy_pack/scope.clj`: the namespace docstring said findings inside
   "the top-level forms the change edits" keep their enforcement. That has
   been inaccurate since EDN entries were split. It now points at
   `edited-forms`. Docstring only.
3. `edited_forms_test.clj`: new `record`, `namespace-source` and
   `twin-records` fixtures and six tests (see Testing Plan). One existing
   assertion changes: `source`'s
   `(ns demo.core (:require [demo.util :as u]))` on line 1 now gives two
   units on line 1.

### Behavior changes

1. A head edit edits only the head's lines: an added or renamed field, a
   renamed record, or changed metadata on its name. Unchanged methods,
   protocol names and the ns docstring stay unedited.
2. An edited method, ns clause or docstring is edited whole. Its siblings
   and the head stay unedited.
3. A method whose text moved to another record, or to another type or
   protocol in the same form, is edited, even when every text still
   occurs as often in the file as before. Moving a method within its own
   group, or reordering whole groups, is not an edit.
4. A comment line between a record's methods lies outside every unit. It
   is edited when the change added it and the record's text changed, as
   an added comment between top-level forms already is.
5. Nothing inside a form the base vouches for whole is edited, so the
   split never widens main's scope. Without the intersection, two cases
   would widen it:
   1. A record the diff reports as moved, with its text unchanged. Its
      lines count as added, and a comment between its methods sits
      outside every unit.
   2. A deletion that makes one record's method identical to another's.
      Without its position, the two copies are ones the base cannot tell
      apart, so the unchanged one would be edited.
6. An added line with more than structural residue stays in scope. Inside
   a part whose text changed, the part is edited. Outside every part, the
   line is edited on its own. In both cases the whole-form reading edits
   the line too, because its form's text changed or the line lies outside
   it.
7. A part's parent is found by position, not by name. Inserting,
   removing or reordering a form of the same kind above a changed record
   (a new `defrecord` above an edited one) shifts the record's position,
   and its methods are then edited as main edits them. A form of another
   kind (a new `defn` helper) shifts nothing. One narrowing remains where
   a shifted position lines up with another record. A method edited to
   equal the same-protocol method of the record that used to sit at its
   record's position is vouched for by that record. EDN entries in
   top-level maps are matched by the same kind of position on main.

### Alternatives considered

1. **Parts inside the head's context, as EDN map heads enclose their
   entries.** A field change then edits every method, which is run 45
   unchanged. Rejected.
2. **Parts in the context of the form's name only.** A rename edits every
   method, and so does a stratum retag: 74 of the 112 top-level
   `defrecord`/`deftype` forms carry `^{:stratum n}` on the name, and the
   pre-commit `stratum-lint --fix` rewrites it. Rejected.
3. **Parts with no parent identity**, as first pushed. Copilot found that
   swapping `(m [_] :safe)` and `(m [_] :unsafe)` between two records left
   every text count unchanged, so each record vouched for the other's
   changed method and both left scope. The same held for two types of one
   `extend-protocol`. Rejected.
4. **A global form index as the parent's position.** A `defn` helper added
   above a record would shift every method's position, so a field edit in
   the same change would edit every method again, as in run 45. Rejected
   for the index among forms of the same opening symbol.
5. **Grouping `ns` parts by their docstring.** A docstring is not a list,
   so the `parse-impls` rule would make it the clauses' group, and a
   docstring edit would edit every clause. Rejected; `ns` is not grouped.
6. **No whole-form intersection.** Simpler, but it leaves the two
   widenings above. The intersection reads content and base twice more
   per changed form file. Scoping runs only when the judge found
   something.
7. **More forms.** A top-level `reify` does not occur in the repo; a
   `reify` inside a `def` or `defn` belongs to that form, which stays
   whole. `extend` with a method map has no top-level use. `defprotocol`
   (58 top-level forms) has the same shape and is a candidate follow-up.
   It was not in the proposed set.

## Testing Plan

Run with `clojure -M:test` in `components/gate` and a
`clojure.test/run-tests` script over the named namespaces.

1. `ai.miniforge.gate.edited-forms-test`: 33 tests, 72 assertions, 0
   failures. Every gate test namespace: 286 tests, 1038 assertions, 0
   failures with `LC_ALL=C.UTF-8`. Under the container's default POSIX
   locale, 3 assertions in `no_secrets_test` and `stale_references_test`
   fail because the JVM reads the non-ASCII test file names as `?`. Those
   namespaces do not use `edited-forms`.
2. With `edited_forms.clj` from main and the new tests, 14 assertions
   fail; on the swap cases main edits the whole records, more than they
   expect. With the first pushed head (parts without parent identity), the
   two swap assertions fail. Two new assertions pass on main by design and pin coverage this
   change must keep: a `defn` stays whole, and a comment between the
   methods of a moved, unchanged record stays unedited.
3. Mutants, each failing at least one assertion:
   1. no whole-form intersection: the twin-records and moved-record
      assertions fail;
   2. the head ending at its first part's start, as an EDN head does: 5
      assertions fail;
   3. parts inside the head's context: both head-edit assertions fail;
   4. `ns` not split: 3 assertions fail;
   5. a `defrecord` head of 2 elements: the record units assertion fails;
   6. `extend-protocol` not split: its units assertion fails;
   7. parts without a position: the cross-record swap fails;
   8. a global form index for the position: the inserted-`defn` assertion
      fails;
   9. no grouping: the `extend-protocol` swap fails;
   10. `ns` grouped: the docstring-edit assertion fails.

   A part's group taken strictly before it, rather than at or before it,
   survives. It changes only a marker part's own context, and both
   readings agree.
4. Replays of runs 45 and 44 against the real files, in the table above.
   A sweep over the 81 repo files with a top-level `defrecord`, `deftype`,
   `extend-type` or `extend-protocol` covers two cases. Each file read
   against itself edits nothing. For 35 swaps of a same-named method
   between two parents or groups, this change keeps both methods in
   scope; the first pushed head drops all 35.
5. `clj-kondo --lint` on both changed Clojure files: 0 errors, 0 warnings.
   Stratum lint at the pinned stratum-lint sha passes, and `--fix` leaves
   both files unchanged.

## Deployment Plan

No migration. Only judge scoping of Clojure source (`.clj`, `.cljc`,
`.cljs`, `.bb`) changes; EDN scoping is unchanged.

## Related Issues/PRs

Found by dogfood runs 44 and 45. Builds on
`docs/pull-requests/2026-12-07-claude-edn-unit-vouched-1796661815.md`
(main fb266cc), whose vouching rule the parts reuse.

## Checklist

- [x] Regression tests fail on the previous code
- [x] Every added line with content stays in scope; scope never widens
- [x] Adversarial review and pinned-standards check
