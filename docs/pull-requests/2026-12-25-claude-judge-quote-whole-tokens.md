<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): a judge quote is held only where its tokens are whole

## Overview

The verify policy gate turns a judge finding into a warning when the code it
quotes sits only on lines the change leaves alone. `placement/quote-spans`
finds the places the file holds the quote, and `placement/placed-line` moves a
finding to the near line that holds it. Both matched the quote as a plain
substring.

A quote that ends on a whole symbol therefore matched inside longer ones.
`(try` matched `(try+` and `(try-self-healing-on-failure e)`. When the change
edited a form holding `(try+`, a finding that quoted `(try` on a function the
change had not edited counted as a quote of the change, and it blocked.

A place now holds a quote only where each end the judge wrote stops at a
token boundary. An end stops there when the quote's character at it, or the
file's character beyond it, does not continue a symbol or keyword. An end the
judge cut with an ellipsis may still stop inside a token, as before.

## Motivation

In a dogfood run, a lint autofix added stratum labels to four functions and
moved them, and the task changed nothing else in them. Each held a plain
`try`, as on main. The judge reported the plain `try` in all four, citing
their lines and quoting `(try`. The scope check excludes label-only changes
from the edited lines, so those lines were not edited. But `(try` also matched
two edited lines elsewhere in the file, one holding `(try+` and one holding
`(try-self-healing-on-failure e)`. The finding was treated as a quote of the
change and blocked the review, and the task spent a redirect on code it had
only moved.

## Changes in Detail

| File | Change |
|------|--------|
| `gate/policy_pack/token_edge.clj` | New namespace. `whole-occurrences` gives each index, from an offset, at which a text holds a part, dropping those where an end named in a set of edges (`:start`, `:end`) runs on into a longer token (`runs-on?`). A token character is a letter, a digit, or `* + ! ? ' < > = / $ % & \| _ # -`. The `.`, `:`, `,` and `;` that end prose are left out, so a quote of a docstring's words still matches before its full stop. `occurrences` moved here from `placement.clj`; for an empty part it now gives each index up to the text's length instead of a sequence that never ends. |
| `gate/policy_pack/placement.clj` | `holds?` and `end-of-parts` match through `whole-occurrences`. `written-ends` gives the ends of a quote the judge wrote from its two cuts. `quote-edges` gives each quote line's written ends, `:start` unless it starts with a leading elision and `:end` unless it ends with a trailing one, and `line-runs` holds each line with its own ends. `quote-spans` passes the quote's outer written ends to `regions`. In a quote split at ellipses, only the first part's start and the last part's end can be written. `placed-line` holds the quote's first line with the ends `first-line-ends` gives: no end where the line was cut. `end-of-parts` now searches from its offset instead of from the text's start. |
| `gate/policy_pack/placement_test.clj` | `(try` is held only at a plain `(try`, and a finding cited at `(try+` moves to it. The same applies to a start the judge wrote and to each line of a quote held across lines. An end cut with an ellipsis still matches inside a token, and a word before a full stop still matches. One existing assertion loses a place: a quote starting at the word `one` no longer matches the `one` inside `done`. |
| `gate/policy_pack/token_edge_test.clj` | `whole-occurrences` on each edge, from an offset, and for an empty part. |
| `gate/policy_pack_scope_test.clj` | A form the change only labelled and moved, quoted at its `(try` beside an edited form holding `(try+`, warns. The same quote cited in the edited form blocks. |

One behaviour change is wider than the case above. A quote whose end the judge
wrote stopping inside a token, with no ellipsis, such as `(defn select-model`
for `(defn select-model-for-agent`, now has no place in the file. The scope
check then judges the finding by its cited line alone: it blocks when that
line is edited, and warns otherwise. Before, the prefix matched and its place
decided. Judge quotes seen in dogfood runs copy whole lines or cut them with an
ellipsis.

The public functions of `placement.clj` keep their arguments.

## Testing Plan

- On main's `placement.clj`, four assertions of the new `placement_test` test
  fail, and so does the changed existing assertion: `(try` matched three
  places, the finding stayed at `(try+`, `y+ (f)` and the two-line quote ending
  in `(try` matched. The assertions for an elided end, for a word before a
  full stop, and for the two-line quote ending in `(try+` pass on main too.
- On main's `placement.clj`, the new `policy_pack_scope_test` test fails:
  the finding on the relabelled form blocks, because `(try` also matched
  the edited `(try+` line, and no warning is reported. The case cited in
  the edited form blocks on main and on this branch.
- The gate brick's 34 test namespaces pass: 388 tests, 1694 assertions.

## Deployment Plan

None. The change applies to the next verify run.

## Related Issues/PRs

- Follows the change that keeps a form the change only relabelled out of the
  edited lines (`2026-12-23-claude-judge-moved-code-not-new.md`).

## Checklist

- [x] Apache 2.0 headers on the new sources
- [x] Stratum labels pass `bb lint:stratum-files`
- [x] clj-kondo clean on changed files
- [x] Gate brick tests pass
