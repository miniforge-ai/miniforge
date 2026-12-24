<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): a judge finding cited far from base code it quotes is the base's

## Overview

The policy gates turn a judge finding inside an edited form into a warning
when the code it quotes sits only on lines the change leaves alone
(`scope/pre-existing?`). That kept a finding on base code blocking when the
judge cited a line far from its quote, and let some findings on the change
through:

1. `pre-existing?` required the finding's cited line to lie inside a place
   the file holds the quote. A judge counts lines itself and can be off by
   more than a form; then no place covers the cited line, and the finding
   blocked.
2. A quote the judge cut short at its end matched only the lines it kept,
   so the code it left out, which may be the change, was outside every
   place. On main, a quote ending in a bare `...` on an edited form's
   untouched head was demoted. A quote whose start is left out is the same
   at its other end.
3. A quote that left code out between its lines matched an unchanged copy
   that holds those lines together and missed the place whose gap holds the
   change.

Now a finding is the base's when it is on a line of its file, the file holds
its quote, its cited line is untouched, and every place the file holds the
quote is untouched: whichever of the two the finding is about, the base had
it. A quote cut short at its end runs on to the end of its top-level form,
as #3289 does for a quote read as parts, and one whose start is left out
runs back to the start of its form. When what the quote holds already ends
or starts the form, the code left out lies past it, so the place runs on to
the file's last line or back to its first. A quote with code left out between
its lines is also read as parts, so a place with lines between them counts
too.

## Motivation

Dogfood run 7 (spec `work/spec-kanban-thrown-run.spec.edn`) failed after 5
redirects. In its second review round, `:policy-review` blocked on rule 211
with this finding:

- cited line 243 of `bases/cli/src/ai/miniforge/cli/workflow_runner.clj`,
  inside `run-workflow-from-spec!`, which the run edited (lines 319-322);
- naming `resume-workflow-from-spec!`, which the run never touched;
- quoting `(try (workflow-resume/resume-context workflow-id-str) (catch
  Exception e ...))`, which the file holds at lines 366-368.

The run then converted that untouched `try` to `try+`, and a later review
blocked the conversion as an unrelated change. Replayed through this
change, the finding matches lines 366-368, its cited line and those lines
are untouched, and it is a warning.

## Changes in Detail

| File | Change |
|------|--------|
| `gate/policy_pack/placement.clj` | `quote-spans` collapses the quote from its lines as `quote-lines` reads them, each without its trailing elision, so an elision on a line before the last does not stay inside it; `collapsed-quote` is removed. A quote `cut-short?` at its end has each place run on to the end of its top-level form (`run-on`), or to the file's last line when the place already ends the form; a quote `cut-front?`, its first line starting with an ellipsis, runs back to the form's start (`run-back`), or to line 1 when the place already starts it. `quote-parts` keeps the parts of a quote that starts with an ellipsis, since `run-back` takes in the start it left out; on main it returned none. The file is read as forms only when a place is widened. A `gapped?` quote, with a trailing elision on a line before its last, is also matched as parts (`quote-parts`), and those places are widened too. #3289's split pattern `elision` is renamed `ellipsis`, beside `trailing-elision`. New public `abridged?`: the quote has an ellipsis anywhere, the judge's or the code's. `placed-line` matches the quote's first line without its trailing elision near the cited line and, when no near line holds it, that line up to any ellipsis (`ellipsis-onward`), as in `(catch Exception e ...))`. `quote-text` takes the pattern to cut. New helpers `near-hits` and `nearest`. |
| `gate/policy_pack/scope.clj` | `pre-existing?` requires a cited line of the file, the quote held somewhere, the cited line untouched, and every place the quote is held untouched, instead of the cited line lying inside one of those places. `placed` leaves a finding whose line is not one of the file's (by `:line-count`, trailing blank lines included) where it is, and keeps a move off the lines the change edits or touches onto a line outside them only when the whole quote, with no ellipsis, starts there; otherwise the finding keeps its cited line. `outside-change?` also requires that no place the file holds the quote is on an edited line: a finding that quotes the change is about it, wherever it is cited. The ns doc points to `pre-existing?` and `placed`, whose docstrings have each condition and why. |
| `gate/policy_pack/placement_test.clj` | `abridged?`, including code after an ellipsis and an ellipsis in the code; an ellipsis before closing brackets, line for line and on one line; a trailing elision on a line before the last, held line for line, on one line and as parts; a gapped quote also matching the place with a line between its parts; a quote held as written but cut short, widened to the end of its form; a quote whose start is left out, back to the start of its form, or of the file when it already starts the form or no forms are known; a quote cut short after its form's last line, held as written or read as parts, on to the file's last line; a quote starting with an ellipsis on one line, read as parts and back to line 1 (on main: no place); an exact match or no match reading no forms; the whole first line matched before its prefix. The check that code after an elision matches nothing is removed: #3289 reads such a quote as parts. |
| `gate/policy_pack_scope_test.clj` | Cited on an untouched line of the edited form, quoting form b elsewhere with its body elided: warns, naming the cited line. Quoting the edited form's own head with its body elided: blocks. Quoting the line the change wrote: blocks. No line, line 0 or past the end, quoting untouched code: blocks. Cited on the line the change wrote, with a prefix that matches only an untouched form below: blocks. The same quoting `(defn ...` or `(defn ...)`: blocks. Quoting with elisions code held unchanged in another form and on one line in the edited form: blocks. Quoting with an elision before its last line an edited form whose gap holds the added line, while an unchanged form holds the quoted lines together, with the last line ending in `...))`, in nothing, or in `...`: blocks. The same quote where every place is untouched and the change is earlier in the form: warns. Cited on an untouched line of add-to-a, quoting `;; tmp` and `1)` with its start left out: blocks. The same, quoting untouched form b with its start left out: blocks. The gap case with its start left out too: blocks. Cited on add-to-a's added line, quoting form b's `[]` and `2)`, with or without an ellipsis, while form a holds `[]` on the line above: blocks. Cited on that line, quoting the untouched `;; tmp` below it in full: warns, naming line 6. Cited on an added form, quoting from the untouched form above into it: blocks. Cited on the changed line, quoting form b's head with an elision: blocks. Cited one line past the file, quoting its untouched last line with an ellipsis: blocks. Cited on a trailing blank line, quoting the edited last form: blocks. Cited on untouched form b, quoting the line the change wrote: blocks. Cited in the edited form beside an untouched copy of its quote, with an added copy inside the form: blocks. |

What blocks after this change:

1. A finding cited on a line the change wrote or touched, whatever it
   quotes (`a-finding-the-change-wrote-or-touched-blocks-test`, including
   "quoting untouched code far from the line it cites").
2. A finding whose quote the file does not hold, or that has no quote.
3. A finding whose quote is held at any touched place.
4. A finding on no line of its file, whatever it quotes.
5. A finding whose quote the judge cut short at its end, when the rest of
   the top-level form holding it has a touched line: the code it left out
   may be the change. On main, a quote ending in a bare `...` that matched
   an edited form's untouched head was demoted; it now blocks.
6. A finding whose quote starts with an ellipsis, when the code before
   what it holds has a touched line: back to the start of the top-level
   form, or to line 1 when the quote holds the form's first line. Without
   its first line the quote matched only the untouched lines after it, and
   the cited-line check that kept such a finding blocking on main is
   relaxed here. A quote that also leaves code out between its lines is
   matched as parts too.
7. A finding cited beside an edited form whose quote keeps code after an
   ellipsis, such as `(defn a ... 10)` cited on the blank line above
   `(defn a`. Placement now moves it onto the form, where it blocks. On
   main it stayed on the blank line outside the edited form and was
   demoted.
8. A finding that a weak match would move off the lines the change edits
   or touches: its quote has an ellipsis, or the whole quote does not start
   at the line it would move to. `(defn ...)` cited on edit-a's changed
   line, with untouched `(defn b` two lines below, and `[]\n  2)` cited on
   add-to-a's added line, with form a's `[]` on the line above, keep their
   cited lines, and so does a quote that starts on untouched code and runs
   into the change. A whole quote with no ellipsis, clear of the change,
   still moves the finding, as on main.
9. A finding whose elided quote is held unchanged in one form and, on one
   line, inside the edited form. The quote is collapsed from its lines with
   their elisions dropped, so the one-line copy is found too.
10. A finding in an edited form whose quote has an elision before its last
    line, when the place whose gap holds the change is touched. Matching the
    quoted lines as if nothing came between them finds only an unchanged
    copy, so the quote is also matched as parts, across any lines between
    them. Run 7's quote elides only its last line, so it is still demoted.
11. A finding cited past the file's last line. `placed` no longer moves
    it onto a near line, so it stays unplaceable; on main it moved onto the
    last line and could be demoted.
12. A finding cited outside the edited forms whose quote the file holds on
    an edited line, such as `10)` cited on untouched form b. On main it
    was demoted by its line alone.
13. Every finding inside an edited form under
    `[:policy-judge :policy-judge/finding-scope] :edited-forms`.

Placement (`placed-line`) still moves a finding only to a line within two
of its cited line. Moving it to a far quote would demote a
finding cited on a written line that quotes base code, which (1) keeps
blocking.

Dropping everything after an elision was the first version of this change.
A quote such as `(let [x ...] (catch E e))` would then shrink to `(let [x`,
match an untouched line, and demote a finding about a new catch. So matching
places drops only a trailing ellipsis, and reads a quote with code after an
ellipsis as parts, in order (#3289). Placement alone falls back to cutting at
any ellipsis, and only when no near line holds the quote's first line: a file
can hold a literal `...`, and the whole first line is the better match.
Moving a finding onto the code its quote starts with cannot demote it on its
own, since demotion still depends on the places.

The merge with #3289 replaced two guards this change had before it. Every
place of a quote with an ellipsis had to lie outside the edited forms, and a
quote with an elision before its last line was never the base's. Both
blocked findings on base code that the edited-lines default demotes
elsewhere. The widened and part-matched places keep the code the judge left
out inside the place, so a change there still blocks.

## Testing Plan

1. `placement_test`, `policy_pack_scope_test` and `policy_pack_test` under
   babashka: 63 tests, 256 assertions, 0 failures.
2. Mutations of the final code, each failing a test:
   1. A trailing elision cutting everything after an ellipsis: 8 failures,
      1 error.
   2. No cited-line check: 3 failures.
   3. No check that the quote is held: 9 failures, 8 errors.
   4. The old rule (cited line inside a place): 1 failure, 2 errors.
   5. No check that the cited line is a line of the file: 4 failures.
   6. Placement with the trailing elision only: 2 failures.
   7. Placement with the ellipsis-cut prefix only: 1 failure.
   8. No guard on placement moves: 2 failures.
   9. Collapsing the quote before dropping its elisions: 1 failure.
   10. An ellipsis in the quote not weakening a move: 1 failure.
   11. `abridged?` only for a trailing elision: 4 failures.
   12. A move off a touched line onto an untouched one kept: 1 failure.
   13. A move kept without the whole quote starting there: 1 failure.
   14. No check that the cited line is one of the file's before placing:
       1 failure.
   15. No move at all: 4 failures, 2 errors.
   16. `outside-change?` ignoring the quote: 3 failures.
   17. A gapped quote not matched as parts: 6 failures.
   18. A cut-short quote not run on: 4 failures.
   19. A quote with its start left out not run back: 7 failures.
   20. The file read as forms on every call: 1 failure.
   21. `run-back` stopping at the form's own start: 3 failures.
   22. `run-on` stopping at the form's own end: 2 failures.
   23. No parts for a quote that starts with an ellipsis: 3 failures.
   24. A quote read as parts and cut short only widened: 1 failure.
   Before the merge, a bracket-tolerant `elision` pattern was dropped from
   each quote line. On the merged code, matching it only at a bare trailing
   ellipsis failed no test: placement's cut at any ellipsis and #3289's
   parts cover the closing-bracket case, so the pattern is removed.
3. Bounding the move by the split lines instead of `:line-count` changes no
   verdict: a finding on a trailing blank line that quotes an edited line
   now blocks through `outside-change?` whether or not it moves. The bound
   follows `:line-count` so all three checks read one definition of the
   file's lines.
4. Run 7's round-2 file and diff, with the judge's quote: places
   `[[366 394]]`, the quote's lines through the end of the untouched
   `resume-workflow-from-spec!`, touched lines `#{319 320 321 322}`, all
   outside the one edited form (lines 208-357): pre-existing.
5. All 30 gate test namespaces under babashka: 376 tests, 1589 assertions.
   The 3 failures and 2 errors are in `format_test`, which fails the same
   way on main under babashka.
6. The commit hook's brick tests.

## Deployment Plan

None. The change applies to the next verify or review run.

## Related Issues/PRs

1. Follows #3243, #3248 and #3256, which added `pre-existing?`, the
   collapsed-quote match and the edited-lines default.
2. #3204 made that default a governance setting; `:edited-forms` is
   unaffected.
3. Merges #3289, which reads a quote with code left out inside it as parts
   and widens its places to the end of their top-level form. This change
   applies the same widening to a quote cut short at its end and to a
   quote with an elision before its last line.

## Checklist

- [x] Apache 2.0 headers unchanged on edited sources
- [x] clj-kondo clean on changed files
- [x] Stratum labels unchanged; no namespace gains a layer
- [x] Gate tests pass under babashka
