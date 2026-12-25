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
it with two checks: the quote must be exactly one string, and one entry of
the file must hold the whole match.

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

1. `placement/one-string` is a pattern for a whole quote: one string, alone
   or as the value of one keyword that holds no ellipsis, with at most a
   comma after it. The character after its first double quote cannot be one
   that follows a closing quote, so an inverted quote does not match.
2. `placement/string-elided?` requires an ellipsis and `one-string`. The
   tokenizer it used (`literal-token`, `delimiter`, `code-text`) is
   deleted. Quotes of several strings, or with brackets, comments or
   character literals, are not one string.
3. `placement/entry-widened` narrows a match only when one entry holds both
   its first and last line. A quote written as one string that the file
   matches from one entry into another falls back to the top-level form.

A quote of two or more whole entries with an ellipsis in one string now
widens to the top-level form too. That can keep a finding blocking that
could warn, never the reverse.

## Testing Plan

1. `placement_test`: both quotes above, the first also within one line that
   holds both entries; an inverted quote that starts with what reads as a
   keyword; an ellipsis after a keyword; a quote of one string matched
   across entries; and one string with no keyword, which still narrows.
   The cases from #3301 pass unchanged.
2. Mutants, each failing at least one assertion: no shape check; the shape
   found anywhere in the quote; any character after the first double quote;
   an ellipsis allowed in the keyword; an entry that holds only the match's
   end; never narrowing.
3. The two findings from the observe-own-prs dogfood run that #3301 was
   written for still narrow to their own entries, `[65 65]` and
   `[263 264]`.
4. `placement-test`, `edited-forms-test`, `policy-pack-scope-test` and
   `policy-pack-catalog-integration-test` pass (71 tests, 308 assertions).

## Deployment Plan

None. Gate change; it takes effect on the next run.

## Related Issues/PRs

1. [#3301](https://github.com/miniforge-ai/miniforge/pull/3301), which
   added the check this PR replaces.

## Checklist

- [x] Both reported quotes widen to the top-level form.
- [x] A match that crosses entries never narrows.
- [x] The dogfood findings still narrow to their own entries.
- [x] Each mutant fails a test.
