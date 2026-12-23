<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): a judge quote that puts a multi-line form on one line still finds its lines

## Overview

The verify policy gate turns a judge finding into a warning when the code it
quotes sits only on lines the change leaves alone. To find those lines,
`placement/quote-spans` matched the quote against the file line for line.

The judge does not always quote line for line. It sometimes puts a form that
spans several lines on one line, with each newline and its indentation
replaced by a single space. No single line of the file holds that one-line
quote, so `quote-spans` found no place for it. The finding was then treated
as quoting nothing the file holds, and it blocked, even when the quoted code
was the base's own and the change had not touched it.

`quote-spans` now also finds the places where the file holds the quote once
whitespace is collapsed. Each non-blank line is collapsed and the lines are
joined by single spaces; every place the joined text holds the collapsed quote
is reported as the lines it starts and ends on. The places found line for line
are kept, and the two sets are merged.

## Motivation

In a dogfood run, a task edited one function in a file. The judge quoted a
four-line `try` form elsewhere in that function as one line. The form was
byte-for-byte the same as on main, on lines the change had not touched. The
finding should have been a warning that the code was already in the base. It
blocked instead.

The implementer then deleted main's `try` form to clear the denial. The
reviewer correctly blocked that out-of-scope change, the implementer put the
form back, and the judge blocked it again. The task spent its redirects going
back and forth on code it was never asked to change.

## Changes in Detail

| File | Change |
|------|--------|
| `gate/policy_pack/placement.clj` | `quote-spans` merges the line-for-line runs (`line-runs`, the previous body moved into its own function) with the whitespace-collapsed matches (`joined-spans`), drops duplicates and sorts them. New helpers: `collapsed`, `collapsed-quote`, `collapsed-lines`, `occurrences`, `joined`, `line-starts`, `line-at`. |
| `gate/policy_pack/placement_test.clj` | One-line quotes of a two-line form, with a trailing elision, and across a blank line; one-line quotes the file does not hold, and a quote that is only an elision. |
| `gate/policy_pack_scope_test.clj` | Inside an edited form, a one-line quote of untouched lines warns. A one-line quote that runs onto an added line blocks. A quote held untouched line for line still blocks when the change added a one-line copy of it. |

The two sets are merged rather than the collapsed match being used only as a
fallback. A finding is demoted only when every place the file holds its quote
is untouched. If the change adds a copy of base code in a different layout,
only the collapsed match finds the copy, and the finding must still block.

`line-starts` keeps the offset where each line starts in a sorted map, and
`line-at` takes the greatest start not past an offset (`rsubseq`), so a
quote that recurs on most lines of a long file costs a lookup per match
rather than a scan of every earlier line.

Blank lines are left out of the joined text. A judge that collapses a quote
also collapses the blank lines inside it, so a collapsed quote can span a
blank line.

Only `quote-spans` changes. `placed-line`, which moves a finding to the line
its quote is on, still matches the quote's first line. For a one-line quote
of a multi-line form it keeps the cited line. If the cited line is outside
the matched place, the finding still blocks.

## Testing Plan

- `placement_test` and `policy_pack_scope_test` cover the cases in the table.
  On main's `placement.clj`, six of the new assertions fail: three in
  `placement_test`, both in the scope test's warn case, and the one-line-copy
  case.
- The quoted form from the dogfood run, checked against the file at the
  task's first round: the match is the form's four lines, and the round's diff
  touched none of them.
- All 30 gate test namespaces: 363 tests, 1465 assertions, 0 failures.

## Deployment Plan

None. The change applies to the next verify run.

## Related Issues/PRs

- Follows the gate change that stopped judge findings on base code from
  blocking, which added `quote-spans` and `pre-existing?`.

## Checklist

- [x] Apache 2.0 headers unchanged on edited sources
- [x] Stratum labels pass `bb lint:stratum-files`; `--fix` leaves `placement.clj` unchanged
- [x] clj-kondo clean on changed files
- [x] Gate brick tests pass
