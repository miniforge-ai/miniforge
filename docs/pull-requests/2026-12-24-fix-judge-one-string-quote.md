<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): a cut-short judge quote stays on one catalog entry only when it is one string

**Branch:** `fix/judge-one-string-quote`

## Overview

Since #3301, a judge quote cut short inside a string is placed on its own
catalog entry rather than on the rest of the file. The check for "inside a
string" read some quotes that span entries as one string. This PR replaces
it with two checks: the quote must be exactly one string, and the text it
matches must lie wholly inside one entry of the file that is one string
too.

## Motivation

A review in another session found that a quote with unbalanced or inverted
double quotes passed the check. Both of these reproduce on main:

1. `:a "First ... :b "done"`. The string left open pairs with the next
   one's opening quote, so the ellipsis reads as inside a string.
2. `one" ... "done`. The first string's closing quote pairs with the second
   one's opening quote, with the same result.

When the code the quote ends with stands in the file twice, the match stops
at the first copy. A change between the copies is then left out, and a
finding about it becomes a warning that does not block.

## Changes in Detail

1. `placement/one-string` is a pattern for one string, alone or as the value
   of one keyword that holds no ellipsis. `placement/string-elided?`
   requires an ellipsis and this shape; the tokenizer it used
   (`literal-token`, `delimiter`, `code-text`) is deleted.
2. `placement/string-entries` gives the exact offsets of each entry of the
   file whose own source is `one-string`, from the columns
   `edited-forms/form-spans` reports. `placement/region-within` narrows a
   match only when it lies inside one of them. Offsets are needed because
   entries can share a line, or even touch, as in `"one":p "done"`.
3. `placement/regions` replaces `joined-spans` and returns those offsets;
   `region-lines` turns them into lines.

These now widen to the top-level form too: a quote of two or more whole
entries with an ellipsis in one string, one with a comma after the string,
and one of a string inside a set, list or tagged value. That can keep a
finding blocking that could warn, never the reverse.

## Testing Plan

1. `placement_test`: both quotes above, the first also within one line that
   holds both entries; a quote of one string matched across entries on
   separate lines, on one line, and on a line one entry ends and the next
   starts on; a quote from one string's closing quote to a touching one's
   opening quote; an ellipsis after a keyword; a quote with no quote marks;
   one matched across two strings of a set; and each kind that still
   narrows. The cases from #3301 pass unchanged.
2. Mutants, each failing at least one assertion: no shape check on the
   quote; the shape found anywhere in it; an ellipsis allowed in the
   keyword; no shape check on the entry; no check of the match's start, or
   of its end; raw columns as offsets; not running on to the entry's end;
   never narrowing.
3. The two findings from the observe-own-prs dogfood run that #3301 was
   written for still narrow to their own entries, `[65 65]` and
   `[263 264]`.
4. `placement-test`, `edited-forms-test`, `policy-pack-scope-test` and
   `policy-pack-catalog-integration-test` pass (71 tests, 318 assertions).

## Deployment Plan

None. Gate change; it takes effect on the next run.

## Related Issues/PRs

1. [#3301](https://github.com/miniforge-ai/miniforge/pull/3301), which
   added the check this PR replaces.

## Checklist

- [x] Both reported quotes widen to the top-level form.
- [x] A match that crosses entries never narrows, whichever lines they share.
- [x] The dogfood findings still narrow to their own entries.
- [x] Each mutant fails a test.
