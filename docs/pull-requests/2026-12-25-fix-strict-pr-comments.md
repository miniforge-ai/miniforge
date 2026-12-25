<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(pr-lifecycle): read every PR comment, or report that the read failed

## Overview

`pr-poller/fetch-pr-comments` now reads through `pr-reviews/fetch-comments`
(#3322). It returns every page of a PR's inline and conversation comments,
or an error result. Before, it read the first page of 100 of each list and
returned ok when only one list was read. `mf pr monitor`, `mf pr respond`
and `mf pr policy-respond` then acted on part of a PR's comments and did not
say so.

## Motivation

`fetch-pr-comments` ran `gh api` once for each list, with `?per_page=100`
and no `--paginate`. It returned an error only when both reads failed. When
one read failed, or its output did not parse (`parse-gh-comments` turned
that into `[]`), it returned the other list's comments as ok. The three
commands that call it are shipped:

1. `mf pr monitor` (`monitor-loop/run-cycle`, through
   `poll-pr-for-new-comments`). The watermark is kept per PR, not per list.
   A cycle that read one list advanced it to the newest comment in that
   list, so a comment in the other list older than that was never new
   again. On a PR with more than 100 comments of one kind, the comments
   past the first 100 were never read.
2. `mf pr respond` (`responder-comments/fetch-actionable-comments-result`)
   fixed the comments it read and reported success.
3. `mf pr policy-respond` (`pr-policy-respond/fetch-comments`) responded to
   the policy comments it read.

`pr-reviews/fetch-comments` already reads every page of both lists and
returns an error unless both are read and every comment fits `PrComment`.
It was not used here because `pr-reviews` required `pr-poller` for that
schema, so `pr-poller` could not require `pr-reviews`.

## Changes in Detail

1. New namespace `pr-lifecycle.schema`. It holds the PR monitor's data
   shapes, moved unchanged from `pr-poller`: `WatermarkEntry`, `PrInfo`,
   `PrComment`, `PrWatermarks` and `Watermarks`. `pr-reviews` checks
   comments against `pr-schema/PrComment` and no longer requires
   `pr-poller`. No code outside `pr-poller` and `pr-reviews` used these
   schemas.
2. `pr-poller/fetch-pr-comments` calls `pr-reviews/fetch-comments`. Its name
   and its ok result, `{:comments [...]}`, are unchanged, so its callers,
   the interface's `fetch-pr-comments` and the tests that redefine it need
   no change. `pr-reviews` builds the same comment maps: id, body, author
   login, author association, created-at, `:review-comment` or
   `:issue-comment`, path, and line (or original line).
3. Removed from `pr-poller`: the two one-page reads, `parse-gh-comments`
   (a `try`/`catch` that turned unparseable output into `[]`) and
   `normalize-comment` (which threw when a comment did not fit
   `PrComment`). Nothing else used them.
4. The error result changes. Before, `:fetch-comments-failed`, only when
   both reads failed. Now, the first failed list's error:
   `:gh-command-failed`, `:gh-exception` or `:gh-output-unparseable`. No
   caller reads the code. `responder-comments` reads the message,
   `monitor-loop/run-cycle` puts the error in the cycle result, and
   `pr-policy-respond` reads neither.
5. `pr-poller` goes from five layers to three, which clears its stratum-lint
   SL003 finding: the schemas left, and the fetch is one call.
6. `pr-reviews` docstrings that described the old reader are updated.

## Testing Plan

New and changed tests. Each test that runs `gh` replaces
`babashka.process/shell` with a stand-in and never calls GitHub. The
pr-lifecycle tests share one, `gh-comment-fixtures/gh-answering`.

1. `pr_poller_test/test-a-poll-reads-both-comment-lists-or-fails` polls
   through the stand-in. Both lists read: each new comment with its type, path, line,
   author and association, and the watermark at the newest. Either list
   unreadable: an error. It replaces `parse-gh-comments-test`, whose
   function is removed.
2. `monitor_state_persistence_test/test-an-unread-comment-list-is-an-error-not-a-quiet-cycle`
   runs a monitor cycle with the conversation comments unreadable. The cycle
   reports `:gh-command-failed` and 0 new comments, and routes nothing. On
   the next cycle that reads both lists, the inline comment is new and
   routed.
3. `fetch_actionable_comments_result_test/test-an-unread-comment-list-is-a-fault-anomaly`:
   `mf pr respond`'s fetch returns its `:fault` anomaly, with gh's message.
4. New `pr_policy_respond_test/test-the-fetch-step-stops-on-an-unread-comment-list`: with both lists read, the
   comments and no error; with the conversation comments unreadable,
   `{:kind :fetch-failed :n 7}` and no comments.

Runs, through the shared JVM scheduler with a temporary `MINIFORGE_HOME`:

1. The four test namespaces above and 17 neighbours (`pr-reviews`, review
   monitor and poll, responder, monitor loop, stack and trust, monitor
   store, state and handlers, merge, classifier, controller, integration,
   policy-eval responder, `pr respond`, `pr monitor`): 220 tests, 733
   assertions, 0 failures, 0 errors.
2. Timing, slowest of three warm runs: each new test under 100 ms; the
   slowest, the monitor cycle test, took 61 ms.
3. Mutants, each run against the tests named:
   1. `fetch-pr-comments` turns an error into no comments: killed by the
      poller, monitor and responder tests. The policy-respond test calls
      the interface var, which holds the original function, so the same
      change made in the interface was run against it: killed.
   2. `pr-reviews/fetch-comments` returns the lists it read (the old
      behaviour): killed by each of the four caller tests.
   3. `poll-pr-for-new-comments` ignores a failed fetch: killed.
   4. `run-cycle` ignores a failed poll: killed.
   5. `fetch-actionable-comments-result` ignores a failed fetch: killed.
   6. `pr-policy-respond/fetch-comments` treats an error as no comments:
      killed.
4. clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files` on every
   changed Clojure file: no findings.

## Deployment Plan

No configuration, data or migration change. Watermark files are read with
the same schemas.

On a failed read:

1. `mf pr monitor` acts on none of the PR's comments, leaves its watermark
   where it was, and reads the PR again at the next poll. The command
   passes the monitor no logger, so the failure is not shown:
   `poll-pr-for-new-comments` logs `:poller/fetch-failed` only when given a
   logger, and `monitor-loop/run-pr-cycle!` does not report a cycle's
   `:error`. This was already so when both reads failed.
2. `mf pr respond` prints "Failed to fetch PR comments" and exits 1.
3. `mf pr policy-respond` prints its fetch-failed message.

Each list now takes one `gh` request per page of 100. The task-runner image
pins gh 2.107.0, which supports `--paginate --slurp`, as #3322 already
relies on.

## Related Issues/PRs

1. #3322 made `pr-reviews/fetch-comments` read every page of both lists or
   return an error. This PR sends `pr-poller/fetch-pr-comments` through it.
   The poller's partial reads were found during the work on #3321 to #3323.
2. #2750: the PR monitor feature set. This PR does not change the
   controller items there.

## Checklist

1. `pr-poller/fetch-pr-comments` reads every page of both lists or returns
   an error.
2. Each of the three callers has a test where one list fails, and none
   treats the error as no comments.
3. No dependency cycle: `pr-poller` → `pr-reviews` → `pr-schema`.
4. Each changed Clojure file has three layers or fewer; no stratum-lint
   warn mode or hook override.
5. New Clojure files carry the Apache 2.0 header.
6. Tests that run `gh` stub it.
7. Each commit is under 200 reportable lines; the PR is under 600.
