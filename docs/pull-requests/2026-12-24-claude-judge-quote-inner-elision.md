<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): a judge quote with part of it left out still finds its lines

## Overview

The verify policy gate turns a judge finding into a warning when the code it
quotes sits only on lines the change leaves alone. `placement/quote-spans`
finds those lines. It matches the quote line for line, and also with
whitespace collapsed so that a quote putting a multi-line form on one line
still matches.

A judge also cuts long quotes short with an ellipsis. `quote-spans` dropped an
ellipsis only at the end of a quote. When the judge left out the middle of a
form, as in `(assoc parsed :passed? false ... (messages/t :verify/timed-out ...))`,
the ellipsis stayed in the text being matched. No line of the file holds
`...`, so the quote matched nothing, and the finding blocked even when every
part of the quote was the base's own code on lines the change had not
touched.

`quote-spans` still matches the quote as written first, as before. Only when
nothing in the file holds it does it read the quote's ellipses as text the
judge left out. It then splits the collapsed quote at each ellipsis and
matches the parts in order. From each place that holds the first part, it
takes the nearest places after it that hold the rest, one after another. The
match runs from the line where the first part starts to the end of the
top-level form that holds the last part, as the file's forms read, or the
latest end when two forms share that line. Where the forms are not known, it
runs to the end of the file. A quote that starts with an ellipsis is not
split: it matches only as written, as on main.

## Motivation

In a dogfood run, a task changed a function's docstring and nothing else in
that function. The judge reported a finding in the function's timeout path and
quoted that code with its middle left out. The code was the same as on main
and sat on lines the change had not touched, so the finding should have been a
warning. It blocked instead, and the task spent a redirect on code it had not
changed.

## Changes in Detail

| File | Change |
|------|--------|
| `gate/policy_pack/placement.clj` | New `elision` regex and `end-of-parts`, which chains a quote's parts in order through the joined text. New `quote-parts`: the collapsed quote split at each elision, blank parts dropped, and none when the quote starts with an elision. New `top-level-forms`, the file's top-level form spans from `edited-forms/form-spans` when the finding's file is read as forms and its content reads, and `widened`, which runs a span on to the latest end of the forms that hold its last line, or to the file's last line. `joined-spans` takes a quote's parts, one part for a whole quote, and reports a span for each place the first part starts where the rest follow. `quote-spans` matches the whole quote first, as on main, and the parts only when that matches nothing. |
| `gate/policy_pack/placement_test.clj` | A quote with an inner `...`, one with `…` whose first part recurs, one with two elisions, one whose short end recurs inside the form, past a comment in the first column, and in the next form, the same quote in a file not read as forms, one whose form starts on the line another form ends on, parts the file holds only in the wrong order, a quote that starts with `...`, and a quote of a line that holds `...` itself. |
| `gate/policy_pack_scope_test.clj` | Inside an edited form, a quote of untouched lines with part left out warns, and so does a quote of an untouched line that holds `...` itself. A quote of the lines either side of an added line, with the added line left out, blocks. A quote of a form's head and a short end, where the nearest end closes an inner form and the form runs onto an added line, blocks: past a comment in the first column, and from the line another form ends on. A quote of an untouched line with the start of its form left out, where the change added a line before it, blocks. |

The match stays conservative. A finding is demoted only when every place the
file holds its quote is untouched, and a match of parts spans every line from
its first part to its last, including the lines left out. A quote whose left-out
middle is a line the change added therefore still blocks.

A judge that leaves out the middle of a form quotes its end, and a short end
such as `))` recurs. The nearest `))` can close an inner form, so a match that
stopped there would leave out lines the quote covers, and a line the change
touched there would not keep the finding blocking. Every later `))` in the
file would join the quote to lines far below it, and a line touched there
would keep the finding blocking for code it is not about. The match therefore
runs to the end of the top-level form that holds the nearest end. Those forms
come from reading the file (`edited-forms/form-spans`), not from its layout:
a comment, a string's continuation line or a closing delimiter in the first
column belongs to the form around it. When one form ends and another starts
on that line, the match runs to the later end of the two. Where the file is not read as forms,
or its content does not read, the match runs to the file's last line, so the
finding keeps blocking whenever the change touched any line from the quote's
start on. Every place that holds the first part still yields its own span, so
a copy of the quoted code on touched lines still blocks.

The parts are tried only after the whole quote matches nothing. A line of
code can hold `...` itself, as in `(println "...")`. Split there, its parts
would also match across the lines that follow and reach a line the change
added, and the finding would block for an unchanged line it quotes exactly.

One case stays open. When a quote's parts span more than one top-level form
and its end occurs again in a later form, the match takes the nearest one, and
a line the change touched between there and the later occurrence does not
keep the finding blocking. A judge quoting one finding across forms, with its
middle left out, has not been seen.

A quote that starts with an ellipsis is not split. The judge left out code
before its first part, and nothing in the quote says where that code starts,
so a match from the first part on could leave out a line the change added
there. Such a quote matches only as written, as on main, and a finding whose
quote nothing holds keeps blocking.

A quote that is only an ellipsis, or only whitespace, still has no parts and
matches nothing, as before. The trailing-elision handling in `quote-lines`,
which matches line for line, is unchanged: it drops an ellipsis at the end of
each quote line, and a line left blank at either end, and a match there covers
only the lines the judge quoted.

Only `quote-spans` changes. `placed-line`, which moves a finding to the line
its quote is on, still matches the quote's first line.

## Testing Plan

- `placement_test` and `policy_pack_scope_test` cover the cases in the table.
  On main's `placement.clj`, the six new `placement_test` assertions for a
  quote with part left out fail, and so do both assertions of the scope
  test's warn case with part left out. On the first version of this branch,
  which ended a match at the next line with text in its first column, these
  fail: the `placement_test` assertions for a comment in the first column,
  for a file not read as forms, for forms that share a line, for a line that
  holds `...` itself and for a quote that starts with `...`; the scope test's
  warn case for that line; and its three new block cases. On the second,
  which ended a match at the first form holding its last line, the
  assertions and the scope test's block cases for forms that share a line
  and for a quote that starts with `...` fail. On the third, which split a
  quote that starts with an ellipsis, the last two fail.
- The quote from the dogfood run, checked against the file at that round:
  the match runs from the quoted form to the end of its function, and the
  round's diff touched none of those lines; it changed the function's
  docstring above them. On main's `placement.clj` the quote matched no place.
- All 30 gate test namespaces: 369 tests, 1540 assertions, 0 failures.

## Deployment Plan

None. The change applies to the next verify run.

## Related Issues/PRs

- Follows the change that matches a judge quote of a multi-line form put on
  one line (`2026-12-23-claude-judge-collapsed-quote.md`).

## Checklist

- [x] Apache 2.0 headers unchanged on edited sources
- [x] Stratum labels pass `bb lint:stratum-files`, which leaves the changed files unchanged
- [x] clj-kondo clean on changed files
- [x] Gate brick tests pass
