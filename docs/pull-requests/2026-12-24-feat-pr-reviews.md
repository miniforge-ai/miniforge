<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(pr-lifecycle): read a PR's reviews and where each reviewer stands

## Overview

Adds `pr-reviews`, which reads a PR's reviews and GitHub's review decision
through `gh` and finds where each reviewer stands. The review monitor's
`compute-review-status` now counts each reviewer's latest position.

This is the first of three stacked PRs for the review half of #2750. The
second, branch `fix/review-poll-parses-2`, makes the monitor's poll use
`pr-reviews`. The third, branch `refactor/remove-unused-triage`, removes the
triage functions the poll stops using.

## Motivation

The PR controller's review monitor cannot see a review (#2750, first
comment). Its poll asks `gh` for a field that does not exist and parses
nothing. The fix needs a reader that asks only for fields `gh` offers, and a
status that follows each reviewer's latest review.

Nothing shipped reaches this code yet. No shipped workflow selects the
`:pr-monitor` phase, and per #2750 its controllers never leave
`:monitoring-ci`, so they never start the review monitor. This PR changes no
path a shipped workflow takes.

## Changes in Detail

### New: `pr_reviews.clj`

1. `fetch-pr-reviews` runs `gh pr view <n> --json reviews,reviewDecision`
   through `ci-checks/run-gh-command`. It returns `{:reviews [...] :decision
   string}`, or an error result when `gh` fails or prints anything but JSON
   holding a list of reviews. Cheshire's parse error is caught at that one
   call and returned as data, as `ci-checks/parse-checks-json` does.
2. `standing-reviews` keeps each reviewer's latest APPROVED,
   CHANGES_REQUESTED or DISMISSED review. A later COMMENTED review leaves it
   as it was.
3. `review-comments` turns the text of each review into a comment of
   `:comment/type :review`, in the shape `pr-poller/fetch-pr-comments` gives.
4. `change-requests` picks the comments a fix should answer, using the
   existing `classifier`: change requests, plus the questions and remarks of
   a reviewer who requests changes. Comments by bots, by authors without a
   trusted association who are not in `:trusted-authors`, and by miniforge's
   own login are left out.
5. A new message key, `:review/no-reviews-list`.

### `review_monitor.clj`

1. The file spanned four strata (0 to 3). Stratum lint allows three per
   file, so it refused any edit to the file. The monitor's copy of
   `run-gh-command`, the same code as `ci-checks/run-gh-command`, is removed
   and the latter called. `new-comments`, whose only caller was the poll, is
   inlined there. The file now spans three strata.
2. `compute-review-status` counts each reviewer's latest position through
   `standing-reviews`. Before, any request for changes, from anyone at any
   time, made the status `:changes-requested` and removed that reviewer from
   the approvers for good. Now an approval after a request counts, and a
   dismissed request does not.
3. Review states are matched in the upper case `gh` prints. Before, they
   were lower-cased first.

### No caller yet

`fetch-pr-reviews`, `review-comments` and `change-requests` get their caller
in `fix/review-poll-parses-2`, which should merge straight after this PR.

## Testing Plan

1. `pr_reviews_test.clj` checks the `gh` arguments and the parsed result,
   error results for a failing `gh` and for bad output, review text as
   comments, and which comments a fix gets.
2. `review_monitor_test.clj` adds a test for latest positions. The existing
   status tests pass unchanged. The tests of the removed `run-gh-command`
   copy and of `new-comments` are removed.
3. Mutation testing: 19 changes to this PR's rules, each breaking one. Each
   fails one of this PR's own tests.
4. Each commit's tests were run on that commit's files; all passed.
5. Each test takes under 20 ms, so they stay in the brick.
6. `gh` is stubbed in every test; no test calls GitHub.

## Deployment Plan

Merge, then `fix/review-poll-parses-2` straight after. No shipped path
changes (see Motivation).

## Related Issues/PRs

1. #2750: the issue. This stack is part 1 of its 2 parts: the review poll.
2. `fix/review-poll-parses-2`: the poll uses `pr-reviews`. Stacked on this
   PR.
3. `refactor/remove-unused-triage`: removes the triage functions the poll no
   longer uses. Stacked on `fix/review-poll-parses-2`.

## Checklist

- [x] Tests written with the code
- [x] Each mutant of the new rules fails a test
- [x] No test calls GitHub
- [x] No new dependency
- [x] Stratum lint passes on every changed file
