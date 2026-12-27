<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(pr-lifecycle): remove the comment triage nothing calls

## Overview

Removes `triage-comments`, `triage/classify-comment`, `triage/parse-comment`
and `triage/non-actionable-indicators`, with their interface exports and
tests. The review monitor was their only caller, and branch
`fix/review-poll-parses-2` moves it to the `classifier`.

This is the third of three stacked PRs for the review half of #2750. It is
based on `fix/review-poll-parses-2` and should merge straight after it.

## Motivation

pr-lifecycle had two comment classifiers for one job: `triage`, used by the
review monitor, and `classifier`, used by `mf pr monitor` (#2750, second
comment). Once the monitor uses `classifier`, the triage functions have no
caller. The no-dead-code rule asks that they go.

## Changes in Detail

1. `triage.clj`: removes `triage-comments`, `classify-comment`,
   `parse-comment` and `non-actionable-indicators`, and their examples in
   the rich comment. Its namespace docstring now says what is left.
2. `triage.clj` keeps `actionable-indicators` and `score-indicators`, which
   the `classifier` scores comments with, and the CI failure and requested
   change functions the fix loop uses.
3. `interface.clj`: removes the `classify-comment` and `triage-comments`
   exports, the triage example in the rich comment, and the "Comment triage"
   line of the namespace docstring. The interface's `categorize-comment`
   export of `classifier/classify-comment` stays.
4. `triage_test.clj`: removes the 13 tests of the removed functions. The 12
   tests of what is left stay.

No code outside pr-lifecycle calls the removed functions or exports.

## Testing Plan

1. The `triage`, `classifier`, `review-monitor`, `review-poll` and `fix-loop`
   tests pass.
2. A search of every brick, project and the development tree finds no
   caller of the removed names.

## Deployment Plan

Merge straight after `fix/review-poll-parses-2`. Nothing calls the removed
functions, so no behaviour changes.

## Related Issues/PRs

1. #2750: the issue. This stack is part 1 of its 2 parts: the review poll.
2. `fix/review-poll-parses-2`: moves the review monitor to the `classifier`;
   the base of this PR.
3. `feat/pr-reviews`: the base of `fix/review-poll-parses-2`.

## Checklist

- [x] No caller of the removed functions remains
- [x] Remaining triage tests pass
- [x] Stratum lint passes on every changed file
