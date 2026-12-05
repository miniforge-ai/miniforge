<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): an added EDN vector element leaves its siblings out of scope

## Overview

Policy-pack scoping demotes an LLM-judge finding to a warning when its line
lies outside the change. `edited-forms/edited-lines` decides which lines
the change edits. In EDN data it splits a map into its head and entries,
but it read a vector as one unit. A registry that is one top-level vector
of maps therefore counted as edited on every line once one element was
appended, and every pre-existing judge finding in it became blocking.

In EDN data a vector's units are now its head (its source before its first
element) and its elements, each element whole. This applies to a
top-level vector and to a vector that is a map entry's value. An element
is never split further, whether it is a map or another vector.

## Motivation

The Linux dogfood loop's run of `n10-tool-execution-audit` appended
elements to `event-type-registry.edn`, a 459-line top-level vector (one
changed line and 26 new ones at its end). `policy-verify` then blocked on
findings at lines 1, 346, 367, 378 and 380, five comments that are
unchanged from main. On the next round the implementer rewrote all five
comments to clear the findings, a change unrelated to the task.

Replayed against that round's real diff, the change now edits lines 458 to
485: the last base element, whose closing line the diff changed, and the
new elements. The five flagged lines are outside it. On main the same
replay edits 471 lines, every line from 15 to 485.

## Changes in Detail

1. `edited_forms.clj`:
   1. New Layer 0 `with-parts` is the second read's edamame `:postprocess`
      (it was `identity`). Each located value carries `:parts`, each
      `[start value split?]`: a map's entries (start at the key, the value
      split in turn) or a vector's elements (start at the element, kept
      whole), and nil for any other value.
   2. `unit-bounds` splits any value with parts whose starts all carry a
      location, instead of only maps. A map's head runs to its first key, a
      vector's to its first element. A metadata-prefixed map or vector is
      read wrapped once more, so its parts carry no location and it stays
      one unit, as a namespaced or metadata-prefixed map already did.
   3. The namespace docstring and the `unit-bounds`, `form-spans`,
      `data-file?` and `data-extension` docstrings name vector heads and
      elements as units.
2. `edited_forms_test.clj`:
   1. `an-edn-entry-is-edited-whole-test` used a multi-line vector as its
      multi-line value. A vector value is now split, so the test uses a
      multi-line string, which keeps the test's subject: an entry whose
      value changes without a new line is edited whole.
   2. The "a top-level vector is one unit" assertion is replaced by
      `edn-units` assertions for a vector's head and whole elements and for
      a metadata-prefixed vector value staying one unit.
   3. New `an-added-vector-element-leaves-its-siblings-unedited-test`: an
      element added above a comment, an element of a vector value, a
      removed element, and a renamed key editing every element of its
      vector.
   4. New `vector-elements-merged-by-deleted-lines-are-edited-test`.

### Why elements stay whole

Map entries are told apart by their enclosing heads: a nested map's head
holds its key. Vector elements have no key, so every element map's head is
`{`. If element maps were split, deleting the lines between two elements
would merge them without adding a line, and the base copies of each entry
would vouch for the merged element. Keeping elements whole makes the
merged element's text new, so it is edited.
`vector-elements-merged-by-deleted-lines-are-edited-test` fails if
elements are split.

### Why the dispatch moved into the read

A Layer 0 helper called from `unit-bounds` puts `unit-bounds` in Layer 1,
`form-spans` in Layer 2 and `edited-lines` in Layer 3. The pre-commit
hook's stratum autofix does exactly that, and the fourth layer fails
SL003. Keeping the map-and-vector `cond` inline in `unit-bounds` would
leave a multi-line `let` binding, which `languages/clojure` (210) rules
out. Attaching the parts during the read keeps three layers. Splitting the
namespace was the other option, and it would move about 150 lines for one
`cond`.

### Behavior changes

1. Adding, editing or removing one element of an EDN vector no longer
   edits the vector's other elements. This holds for a vector-valued key
   too, so an element added to a rule list in a policy pack leaves its
   sibling elements out of scope.
2. Removing a whole element edits no line, as removing a whole map entry
   or top-level form already did. A deleted line inside a multi-line
   element still edits that element.
3. Lists and sets in EDN data stay one unit. Clojure source is unchanged.

## Testing Plan

1. Against main's source, the three added-element assertions and the new
   `edn-units` vector assertion fail. The renamed-key, metadata-prefixed
   vector and merged-elements assertions pass there, as they should.
2. With elements split (the `with-parts` vector flag set to true), the
   merged-elements test and the `edn-units` vector assertion fail.
3. All 26 gate test namespaces, with a UTF-8 locale and the DAC override
   capabilities dropped: 270 tests, 0 failures.
4. Replay against the dogfood run's registry diff: edited lines 458 to
   485; the flagged lines 1, 346, 367, 378 and 380 are outside the change.
5. `stratum-lint --fix` leaves `edited_forms.clj` unchanged, and the plain
   lint pass reports nothing.

## Deployment Plan

No migration. Only judge scoping of `.edn` files changes.

## Related Issues/PRs

Found by the Linux dogfood loop (`n10-tool-execution-audit` run). Extends
the EDN map-entry scoping of
`docs/pull-requests/2026-12-04-claude-edn-entry-scope-179638905511537.md`.

## Checklist

- [x] Regression tests fail on the previous code
- [x] Adversarial review and pinned-standards check
