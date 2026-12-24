<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): a judge finding cited far from base code it quotes is the base's

## Overview

The policy gates turn a judge finding inside an edited form into a warning
when the code it quotes sits only on lines the change leaves alone
(`scope/pre-existing?`). Two things kept that from working when the judge
cited a line far from its quote, or cut its quote short before the closing
brackets:

1. `pre-existing?` required the finding's cited line to lie inside a place
   the file holds the quote. A judge counts lines itself and can be off by
   more than a form; then no place covers the cited line, and the finding
   blocked.
2. Placement dropped an elision only at the very end of a quote line. A
   quote that elides a form's body and keeps its closing brackets, as in
   `(catch Exception e ...))`, matched no line.

Now an elision is dropped with the closing brackets after it. A finding is
the base's when it is on a line of its file, the file holds its quote, its
cited line is untouched, and every place the file holds the quote is
untouched: whichever of the two the finding is about, the base had it. A
quote with an elision may have left the change out, so for one every place
must also lie outside the forms the change edits.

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
| `gate/policy_pack/placement.clj` | `elision` (was `trailing-elision`) matches an ellipsis followed by nothing but closing brackets, which `quote-text` and `quote-lines` drop. Code after an ellipsis stays in the quote. `quote-spans` collapses the quote from its lines, each without its elision, so an elision that is not the last does not stay inside it; `collapsed-quote` is removed. New public `abridged?`: the quote has an ellipsis anywhere, the judge's or the code's. `placed-line` matches the quote's first line without its elision near the cited line and, when no near line holds it, that line up to any ellipsis (`ellipsis-onward`). New public `gapped?`: the quote has an elision before its last line. New helpers `near-hits` and `nearest`. |
| `gate/policy_pack/scope.clj` | `pre-existing?` requires a cited line of the file, the quote held somewhere, the cited line untouched, and every place the quote is held untouched, instead of the cited line lying inside one of those places. For a quote with an ellipsis (`placement/abridged?`), every place must also lie outside the edited forms. `placed` leaves a finding whose line is not one of the file's (by `:line-count`, trailing blank lines included) where it is, and keeps a move off the lines the change edits or touches onto a line outside them only when the whole quote, with no ellipsis, starts there; otherwise the finding keeps its cited line. `outside-change?` also requires that no place the file holds the quote is on an edited line: a finding that quotes the change is about it, wherever it is cited. A quote with an elision before its last line (`placement/gapped?`) is never the base's, since the change may sit in the gap. The ns doc points to `pre-existing?`, whose docstring has each condition and why. |
| `gate/policy_pack/placement_test.clj` | `abridged?`, including code after an ellipsis and an ellipsis in the code; quotes with an elision before closing brackets, line for line and on one line; code after an elision kept; an elision that is not the last, held both line for line and on one line; the whole first line matched before its prefix; `gapped?`. |
| `gate/policy_pack_scope_test.clj` | Cited on an untouched line of the edited form, quoting form b elsewhere with its body elided: warns, naming the cited line. Quoting the edited form's own head with its body elided: blocks. Quoting the line the change wrote: blocks. No line, line 0 or past the end, quoting untouched code: blocks. Cited on the line the change wrote, with a prefix that matches only an untouched form below: blocks. The same quoting `(defn ...` or `(defn ...)`: blocks. Quoting with elisions code held unchanged in another form and on one line in the edited form: blocks. Quoting with an elision before its last line an edited form whose gap holds the added line, while an unchanged form holds the quoted lines together: blocks. Cited on add-to-a's added line, quoting form b's `[]` and `2)`, with or without an ellipsis, while form a holds `[]` on the line above: blocks. Cited on that line, quoting the untouched `;; tmp` below it in full: warns, naming line 6. Cited on an added form, quoting from the untouched form above into it: blocks. Cited on the changed line, quoting form b's head with an elision: blocks. Cited one line past the file, quoting its untouched last line with an ellipsis: blocks. Cited on a trailing blank line, quoting the edited last form: blocks. Cited on untouched form b, quoting the line the change wrote: blocks. Cited in the edited form beside an untouched copy of its quote, with an added copy inside the form: blocks. |

What still blocks is unchanged:

1. A finding cited on a line the change wrote or touched, whatever it
   quotes (`a-finding-the-change-wrote-or-touched-blocks-test`, including
   "quoting untouched code far from the line it cites").
2. A finding whose quote the file does not hold, or that has no quote.
3. A finding whose quote is held at any touched place.
4. A finding on no line of its file, whatever it quotes.
5. A finding whose quote has an elision and is held inside an edited form,
   since the elided code may be the change. On main, a quote ending in a
   bare `...` that matched an edited form's untouched head was demoted;
   it now blocks.
6. A finding cited beside an edited form whose quote keeps code after an
   ellipsis, such as `(defn a ... 10)` cited on the blank line above
   `(defn a`. Placement now moves it onto the form, and its quote matches no
   place, so it blocks. On main its quote matched no line, it stayed on the
   blank line outside the edited form, and it was demoted.
7. A finding that a weak match would move off the lines the change edits
   or touches: its quote has an ellipsis, or the whole quote does not start
   at the line it would move to. `(defn ...)` cited on edit-a's changed
   line, with untouched `(defn b` two lines below, and `[]\n  2)` cited on
   add-to-a's added line, with form a's `[]` on the line above, keep their
   cited lines, and so does a quote that starts on untouched code and runs
   into the change. A whole quote with no ellipsis, clear of the change,
   still moves the finding, as on main.
8. A finding whose elided quote is held unchanged in one form and, on one
   line, inside the edited form. The quote is collapsed from its lines with
   their elisions dropped, so the one-line copy is found too.
9. A finding in an edited form whose quote has an elision before its last
   line. Matching joins the quoted lines as if nothing came between them,
   so an edited form with the change in the gap is not found, and an
   unchanged copy elsewhere could make the finding look like the base's.
   Run 7's quote elides only its last line, so it is still demoted.
10. A finding cited past the file's last line. `placed` no longer moves
    it onto a near line, so it stays unplaceable; on main it moved onto the
    last line and could be demoted.
11. A finding cited outside the edited forms whose quote the file holds on
    an edited line, such as `10)` cited on untouched form b. On main it
    was demoted by its line alone.
12. Every finding inside an edited form under
    `[:policy-judge :policy-judge/finding-scope] :edited-forms`.

Placement (`placed-line`) still moves a finding only to a line within two
of its cited line. Moving it to a far quote would demote a
finding cited on a written line that quotes base code, which (1) keeps
blocking.

Dropping everything after an elision was the first version of this change.
A quote such as `(let [x ...] (catch E e))` would then shrink to `(let [x`,
match an untouched line, and demote a finding about a new catch. So only
closing brackets go with the elision when matching places. Placement alone
falls back to cutting at any ellipsis, and only when no near line holds the
quote's first line: a file can hold a literal `...`, and the whole first line
is the better match. Moving a finding onto the code its quote starts with
cannot demote it on its own, since demotion still depends on the strict
match.

## Testing Plan

1. `placement_test`, `policy_pack_scope_test` and `policy_pack_test` under
   babashka: 64 tests, 231 assertions, 0 failures.
2. Mutations, each failing a test. Counts for 1–9, 11 and 13 are from the
   commit that added each check:
   1. Elision only at the end of a line: 5 failures, 2 errors.
   2. Drop everything after any elision: 2 failures.
   3. No cited-line check: 1 failure.
   4. No check that the quote is held: 9 failures, 8 errors.
   5. The old rule (cited line inside a place): 1 failure, 2 errors.
   6. No elided-quote guard: 2 failures.
   7. No check that the cited line is a line of the file: 6 failures.
   8. Placement with the strict elision only: 2 failures.
   9. Placement with the ellipsis-cut prefix only: 1 failure.
   10. No guard on placement moves: 3 failures.
   11. Collapsing the quote before dropping its elision: 2 failures.
   12. An ellipsis in the quote not weakening a move: 1 failure.
   13. A quote with an elision before its last line counting as the base's:
       1 failure.
   14. `abridged?` only for a trailing elision: 2 failures.
   15. A move off a touched line onto an untouched one kept: 1 failure.
   16. A move kept without the whole quote starting there: 1 failure.
   17. No check that the cited line is one of the file's before placing:
       1 failure.
   18. No move at all: 5 failures, 2 errors.
   19. `outside-change?` ignoring the quote: 3 failures.
3. Bounding the move by the split lines instead of `:line-count` changes no
   verdict: a finding on a trailing blank line that quotes an edited line
   now blocks through `outside-change?` whether or not it moves. The bound
   follows `:line-count` so all three checks read one definition of the
   file's lines.
4. Run 7's round-2 file and diff, with the judge's quote: places
   `[[366 368]]`, touched lines `#{319 320 321 322}`, all outside the one
   edited form (lines 208-357): pre-existing.
5. All 30 gate test namespaces under babashka: 377 tests, 1564 assertions.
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

## Checklist

- [x] Apache 2.0 headers unchanged on edited sources
- [x] clj-kondo clean on changed files
- [x] Stratum labels unchanged; no namespace gains a layer
- [x] Gate tests pass under babashka
