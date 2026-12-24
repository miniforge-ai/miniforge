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

`quote-spans` now splits the collapsed quote at each ellipsis and matches the
parts in order. From each place that holds the first part, it takes the
nearest places after it that hold the rest, one after another. The match then
runs on to the last place that holds the last part within the same top-level
unit of the file, such as a top-level form. It spans from the line where the
first part starts to the line where it ends.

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
| `gate/policy_pack/placement.clj` | New `elision` regex and `end-of-parts`, which chains a quote's parts in order through the joined text. `quote-parts` replaces `collapsed-quote`: the collapsed quote split at each elision, blank parts dropped. New `unit-start` regex, `unit-lines`, `unit-offsets` and `last-in-unit`, which carry a match on to the last place in its unit that holds the last part. `joined-spans` takes the parts and the unit lines and reports a span for each place the first part starts where the rest follow. `quote-spans` uses `quote-parts`. |
| `gate/policy_pack/placement_test.clj` | A quote with an inner `...`, one with `…` whose first part recurs, one with two elisions, one whose short end recurs inside the form and in the next one, and parts the file holds only in the wrong order. |
| `gate/policy_pack_scope_test.clj` | Inside an edited form, a quote of untouched lines with part left out warns. A quote of the lines either side of an added line, with the added line left out, blocks. |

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
runs to the last place that holds the end within the same top-level unit: the
lines from one with text in its first column up to the next, such as a
top-level form. In a file where every line starts in the first column, such
as Markdown, each line is its own unit and the nearest place stands. Every
place that holds the first part still yields its own span, so a copy of the
quoted code on touched lines still blocks.

A quote that is only an ellipsis, or only whitespace, still has no parts and
matches nothing, as before. The trailing-elision handling in `quote-lines`,
which matches line for line, is unchanged.

Only `quote-spans` changes. `placed-line`, which moves a finding to the line
its quote is on, still matches the quote's first line.

## Testing Plan

- `placement_test` and `policy_pack_scope_test` cover the cases in the table.
  On main's `placement.clj`, the four new matching assertions in
  `placement_test` fail, and so do both assertions of the scope test's new
  warn case. The assertion for a recurring short end also fails when the
  match stops at the nearest place.
- The quote from the dogfood run, checked against the file at that round:
  the match runs from the quoted form to the end of its function, and the
  round's diff touched none of those lines; it changed the function's
  docstring above them. On main's `placement.clj` the quote matched no place.
- All 30 gate test namespaces: 369 tests, 1531 assertions, 0 failures.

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
