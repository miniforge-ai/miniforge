<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(pr-lifecycle): the review monitor reads the reviews it polls

## Overview

The PR controller's review monitor decides when a PR is approved and which
review comments a fix should answer. On main every poll fails, and a poll
that got through would parse nothing. This PR makes the poll read GitHub's
reviews, review decision and comments.

This is the second of three stacked PRs for the review half of #2750. It is
based on branch `feat/pr-reviews`, which adds `pr-reviews`. Branch
`refactor/remove-unused-triage`, stacked on this one, removes the triage
functions this PR leaves without callers: `triage-comments`,
`triage/classify-comment`, `triage/parse-comment` and
`triage/non-actionable-indicators`. It should merge straight after this PR.

## Reachability

Nothing shipped runs this poll, before or after this PR:

1. The poll's only caller is `controller/run-lifecycle!`, through
   `start-review-monitoring!` and `run-review-monitor`. `run-lifecycle!` has
   no production caller, only tests and its interface export.
2. `workflow.dag-monitor` creates controllers but calls only
   `attempt-merge!`, so per #2750 they never leave `:monitoring-ci`. No
   shipped workflow selects the `:pr-monitor` phase that runs it.
3. `mf pr monitor` runs `monitor_loop.clj`, which reads comments through
   `pr-poller` and never calls the review monitor or the controller.

The PR monitor feature set is being finished rather than removed, and this
poll is part of it. This PR adds no caller, so it changes no path a shipped
workflow takes.

## Motivation

From #2750's first comment:

1. `get-pr-comments` asked `gh pr view` for `comments,reviewComments`. `gh`
   has no `reviewComments` field, so it rejects the call, and every poll
   returned `:unknown`.
2. Had the call worked, the poll still parsed nothing: reviews and comments
   were empty vectors marked "Would parse from".

## Changes in Detail

### What a poll reads

1. Reviews and the decision, through `pr-reviews/fetch-pr-reviews`.
2. Inline and conversation comments, through the new
   `pr-reviews/fetch-comments`. It reads the same two REST lists as
   `pr-poller/fetch-pr-comments`, the reader `mf pr monitor` uses, into the
   same comment shape. Unlike that reader, which returns whatever it could
   read from the first page of each, it reads every page through
   `gh api --paginate --slurp`, and fails unless every page of both lists is
   read and every comment fits `pr-poller/PrComment`. A poll so never
   decides on part of the feedback. A `gh` without `--slurp` rejects the
   call, and the poll is then `:unknown`; the task-runner image pins gh
   2.107.0, and `opsv-provider-github` already passes the flag.
   `pr-reviews` now parses `gh` output with `parse-string-strict`. Cheshire's
   `parse-string` reads a top-level list lazily, so output cut short threw
   when the list was walked, outside the parse's handler, and stopped the
   poll instead of making it `:unknown`.
   The text of each review is added as a comment of type `:review`.
3. The login whose comments are ignored: the monitor's new `:self-author`
   option, else `pr-poller/current-github-login`. It is read once and kept.
4. When any of the three cannot be read, the poll is `:unknown`, logs the
   errors and tracks nothing, so the next poll returns the same comments.

### What a poll decides

1. Trusted reviewers: those with an OWNER, MEMBER or COLLABORATOR
   association, or a login in the new `:trusted-authors` option. Other
   reviews do not count.
2. Changes requested: GitHub's decision says so, or a trusted reviewer's
   latest position is a request for changes.
3. Approved, when GitHub gives a decision: only when it is APPROVED. MEMBER
   means a member of the organization, not write access to the repository,
   and GitHub's decision counts only the approvals the branch's rules
   accept. GitHub's approval counts as one; when `:required-approvals` is
   above one, trusted approvals count the rest.
4. Approved, when GitHub gives no decision: GitHub gives none when the base
   branch requires no review, as on this repository. Trusted approvals are
   then counted against `:required-approvals`. Without this case the monitor
   could never approve such a PR.
5. Otherwise pending.
6. The comments a fix gets: those the `classifier` calls change requests,
   plus the questions and remarks of a trusted reviewer whose latest review
   requests changes. Comments by bots, by untrusted authors and by
   miniforge's own login never reach a fix.
7. Each comment is returned once, keyed by its type and id. Only returned
   comments are tracked, so a remark that asked for nothing is returned once
   its author requests changes.
8. The approved and changes-requested events fire when the status becomes
   that status, as before. The changes-requested event now carries the
   comments for the fix; no code reads that field.

### Other changes

1. `parse-review-decision` returns nil for a blank decision, so the poll can
   tell no decision from REVIEW_REQUIRED. Only the poll calls it.
2. `track-comment!` keys each comment on `:comment/type` and `:comment/id`,
   because inline, conversation and review comments have separate ids.
3. `create-review-monitor` drops its `:triage-policy` option. Its callers
   are `controller.clj`, which never passed it, and the interface. No config
   key names it.
4. The poll result drops `:new-comments`, which no code read.
5. Removed: `get-pr-reviews`, `get-pr-comments` and
   `extract-review-comments`, with their tests, and the poll tests that
   stubbed the first two.
6. Log messages come from the message catalog: `:review/poll-failed`,
   `:review/events-generated` and `:review/monitor-started`. The catalog
   also gains `:review/no-comments-list`, the error of a comment list that
   is not a list of comments.
7. Docstrings in `interface.clj` and `fix_prompt.clj` describe the new
   options and comment shape.

## Testing Plan

1. `review_poll_test.clj` polls through a stand-in for `gh` that, like
   `gh`, rejects a `--json` field it does not offer. It covers GitHub's
   decision, a base branch that requires no review, a request for changes
   reaching the fix once, who is trusted, and unreadable reviews, login or
   either comment list, including inline comments cut short.
2. `review_monitor_test.clj` covers the status rules, tracking and options.
   `pr_reviews_test.clj` covers `fetch-comments`: the commands it runs, two
   pages of one list and both lists read and typed, and an error when
   either list fails on any page, is cut short, is not JSON or is not pages
   of comments.
3. Mutation testing: 49 changes to the code of this PR and
   `feat/pr-reviews`, each breaking one rule. Each fails a test.
4. The `classifier`, `triage`, `controller`, `integration`, `ci-fix-prompt`,
   `pr-poller` and `fix-loop` tests pass: 116 tests, 375 assertions.
5. Each planned commit of the stack was loaded in turn and its tests run;
   all passed.
6. `gh` is stubbed in every test. A guard around the test run recorded no
   call to `gh` that a test had not stubbed.
7. Over 10 runs, each test's median is under 25 ms and its slowest run
   under 50 ms, so they stay in the brick.
8. One poll of each of three merged PRs here, through the real `gh`, read
   their reviews, comments and the signed-in login without error and
   returned `:pending` with nothing for a fix. That is right for them: no
   review approves or requests changes, Copilot's reviews are untrusted,
   and the other reviews are the signed-in login's own replies.

## Deployment Plan

Merge after `feat/pr-reviews`, then `refactor/remove-unused-triage`
straight after. No shipped path changes (see Reachability).

## Related Issues/PRs

1. #2750: the issue. This stack is part 1 of its 2 parts: the review poll.
2. `feat/pr-reviews`: adds `pr-reviews`; the base of this PR.
3. `refactor/remove-unused-triage`: removes `triage-comments`,
   `triage/classify-comment`, `triage/parse-comment` and
   `triage/non-actionable-indicators`, which this PR leaves without callers.
   It should merge straight after this PR.
4. #2263 changes `mf pr monitor`. It touches `interface.clj` and the message
   catalog, in other places.

## Follow-ups

1. Part 2 of #2750: the PR monitor loop advances each controller every
   cycle. These must be fixed before anything shipped calls the controller's
   review steps:
   1. Each PR needs a worktree on its own branch (#2750, third comment).
   2. After a review fix, the request for changes stands until the reviewer
      reviews again, and `start-review-monitoring!` creates a new monitor
      with an empty tracker. The next poll returns `:changes-requested` with
      the same comments, and the controller fixes again. The bound is
      `:max-fix-iterations`, 5 by default, counted across CI and review
      fixes; then the controller fails. Each repeat costs an agent fix
      session, a push to the PR branch and a CI run.
   3. `run-lifecycle!` passes the fix only the comments of the poll that
      stopped the monitor. Comments returned by earlier `:pending` polls are
      tracked and not returned again, so the fix does not see them.
   4. `fix-review-feedback` reads `:comment-id` from the first comment to
      reply on and resolve its conversation after the fix. The classifier's
      comments, like triage's before them, keep the id under `:comment`, so
      the fix loop skips that step with the reason "no comment-id".
2. `pr-poller/fetch-pr-comments` reads one page of 100 of each kind and
   returns ok when either list reads. This is on main, outside this PR.
   `mf pr monitor` reaches it through `pr_monitor.clj`,
   `run-pr-monitor-loop`, `monitor-loop/run-cycle` and
   `pr-poller/poll-pr-for-new-comments`. `responder-comments` and
   `pr_policy_respond.clj` call it too. On a PR past 100 comments of a kind,
   those callers miss the rest.
3. Under a GitHub App token, `gh api user` may fail. Every poll would then
   be `:unknown` unless `:self-author` is passed. This is not verified.
4. The classifier treats Copilot as an untrusted contributor, so its review
   comments never reach a fix.

## Checklist

- [x] Tests written with the code
- [x] Each mutant of the new rules fails a test
- [x] No test calls GitHub
- [x] No new dependency
- [x] Stratum lint passes on every changed file
