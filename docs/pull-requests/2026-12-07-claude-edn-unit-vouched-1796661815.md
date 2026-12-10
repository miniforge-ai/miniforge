<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): an unchanged unit stays out of scope beside an added line

## Overview

Policy-pack scoping demotes an LLM-judge finding to a warning when its line
lies outside the change. `edited-forms/edited-lines` decides which lines
the change edits. It marked every unit that holds an added line as edited,
even when the unit's own text is unchanged and the change on that line
lies outside it. Removing a catalog's last entry moves the map's closing
`}}` onto the entry above, so that unchanged entry became edited and its
pre-existing findings blocked. Appending an entry after the last one does
the same, since `}}` moves off the previous entry's line.

A unit that holds an added line is now edited only when the base cannot
vouch for it, counting every unit, so a pasted copy still outnumbers its
original and stays edited. An added line inside units is still edited on
its own when it holds more than whitespace, commas and closing delimiters
outside them, such as an added trailing comment.

## Motivation

The Linux dogfood loop's run of `progress-detector-stage-3` reached review
on its first task, and the reviewer approved it. `policy-review` then
blocked on one localization finding at `en-US.edn:44`,
`:tool-profile/schema-violation "Tool profile fails ToolProfile schema
validation"`, an entry unchanged from main. The task had removed the
catalog's last entry, `:config/empty-layers`, so the diff changed line 45
from `"Tool profile fails ToolProfile schema validation"` to the same text
followed by `}}`. That one added line put the whole entry, lines 44 and
45, in scope.

Replayed against that task's real diff, main edits lines 44 and 45 of the
catalog; this change edits none. The PR that split vector elements noted
the same widening in its own replay ("the last base element, whose closing
line the diff changed"); this run is the first denial traced to it.

## Changes in Detail

1. `edited_forms.clj`:
   1. `edited-lines` keeps the two groups it already had: units that hold
      an added line and units that hold none. A unit that holds none is
      checked as before, against the other units that hold none. A unit
      that holds an added line is edited only when `unmatched-forms`,
      counting every unit, finds the base cannot vouch for it. Counting
      every unit keeps a pasted copy inserted above its original edited
      and leaves the original unedited, as the existing tests require.
   2. An added line inside units is also edited on its own when
      `foreign-text?` finds more than structural residue outside the units
      on it. New Layer 0 `structural-residue` (whitespace as the reader
      skips it, `Character/isWhitespace`, commas and closing delimiters),
      `covered-columns` (the columns of a line a unit covers)
      and `uncovered-text` (the line's other characters) compute that
      residue.
   3. `form-spans` carries each unit's `:start-col` and `:end-col` (1-based,
      the end exclusive), the edamame columns its `:text` already uses.
   4. The namespace and `edited-lines` docstrings state the new rule.
2. `edited_forms_test.clj`:
   1. The assertion "an entry on its map head's last line edits the head
      with it" moves into a new test and now expects the head unedited.
      The head's text is unchanged, and the edited entry's line is in
      scope either way.
   2. New assertions: a removed last entry and an appended entry leave the
      entry above unedited; an appended vector element leaves the previous
      last element unedited; a trailing comment beside an unchanged catalog
      entry or top-level form is edited on its line; a top-level form moved
      below its sibling with its text unchanged is unedited; a non-ASCII
      space (U+2003) beside the entry above is residue like any other
      whitespace.
   3. A new test checks the columns `form-spans` reports.

### Behavior changes

1. A unit whose text and context match the base is no longer edited by an
   added line it shares with a change outside it: closing delimiters moved
   onto or off its line, an edited sibling on the same line, or its map's
   head on its first entry's line. That last case reverses a documented
   widening of the map-entry PR (an edit to a map's first entry also
   edited the head's lines).
2. A unit moved within the same context (cut and pasted, its text
   unchanged, the base copy gone) is no longer edited. Its findings
   predate the change, as for any other unchanged unit.
3. A pasted copy that outnumbers the base copies is still edited, and so
   is any unit whose text or context changed.
4. An added line inside units that holds anything besides whitespace,
   commas and closing delimiters outside them is edited on its own, so a
   trailing comment added beside an unchanged unit stays in scope.
   Before, the whole unit was edited; now only that line is.

Every line this change edits was edited before: an added line inside units
lies in a unit that holds it, which edited that unit before, and every unit
edited now either holds an added line or is a unit holding none that the
base already could not vouch for. The change only narrows scope.

### Alternatives considered

1. Vouching every unit against every unit, ignoring added lines, also
   fixes the run's denial, but a pasted copy then makes its unchanged
   original edited too, which the existing paste tests reject.
2. Dropping closing delimiters from an added line before deciding whether
   it edits its unit leaves the edited-sibling and map-head cases wide,
   and treats a delimiter that moved an entry into another map as no
   change. Comparing each unit with the base covers both: such a move
   changes the entry's context.

## Testing Plan

Run with `clojure -M:dev:test` and a `clojure.test/run-tests` script over
the named namespaces.

1. `ai.miniforge.gate.edited-forms-test` and every gate test namespace:
   280 tests, 1023 assertions, 0 failures.
2. With `edited_forms.clj` from main and the new tests, 8 assertions fail:
   both column assertions, the moved form, and the five
   edit-beside-an-unchanged-unit cases. The two trailing-comment assertions
   pass on main by design; they pin coverage this change must keep.
3. Mutants, each failing at least one assertion:
   1. vouching touched units against touched units only, or untouched
      units against every unit: the two paste tests fail;
   2. no `foreign-text?` check: both trailing-comment assertions fail;
   3. every added line inside units edited: 5 assertions fail;
   4. residue limited to whitespace: both removed-last-entry cases fail;
   5. the start or the end column off by one: 5 and 4 assertions fail;
   6. residue whitespace limited to ASCII (`\s`): the U+2003 case fails.
4. Replay of the run's real catalog diff (base and head `en-US.edn`, added
   line 45): main edits lines 44 and 45, this change edits none.
5. `clj-kondo --lint` on both files: 0 errors, 0 warnings. Stratum lint
   passes, and `--fix` leaves both files unchanged.

## Deployment Plan

No migration. Only judge scoping of form files (`.clj`, `.cljc`, `.cljs`,
`.bb`, `.edn`) changes.

## Related Issues/PRs

Found by the Linux dogfood loop (`progress-detector-stage-3` run). Refines
`docs/pull-requests/2026-12-04-claude-edn-entry-scope-179638905511537.md`
and `docs/pull-requests/2026-12-05-claude-edn-vector-elements-1796493345.md`.

## Checklist

- [x] Regression tests fail on the previous code
- [x] Adversarial review and pinned-standards check
