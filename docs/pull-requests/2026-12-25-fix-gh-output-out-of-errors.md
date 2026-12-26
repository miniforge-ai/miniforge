<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(pr-lifecycle): keep gh output out of error data and logs

## Overview

When pr-lifecycle could not read gh's output, the error carried that
output whole (`{:raw output}`), and the PR monitors logged errors whole.
One malformed comment list wrote every comment body of the PR into the
log. Errors now carry the output's byte count and where or what the
reader found. Parse errors carry a catalog message instead of the JSON
parser's, which can quote the input. The three monitors log only an
error's code and message.

## Motivation

1. `pr-reviews` put `{:raw output}` into three errors: the parse failure
   (#3321) and the two shape errors for comment pages and reviews (#3322).
   Since #3345, `pr-poller/poll-pr-for-new-comments` returns those errors,
   and its `:poller/fetch-failed` warn logged `:error (:error result)`
   whole. So the PR's comment and review text, of any size, went into the
   log entry.
2. The parse failure's message was `(ex-message e)`. jackson-core comes
   from datalevin's jsonista, which supersedes cheshire 5.13.0's 2.17.0.
   The dev classpath resolves 2.21.2, and the miniforge project, which the
   CLI is built from, resolves 2.18.2. Since Jackson 2.16,
   `INCLUDE_SOURCE_IN_LOCATION` is off by default, so on both the location
   reads `[Source: REDACTED ...]`. The message still quotes the token the
   parser refused. For `[[{"body": X}]]` it begins
   `Unrecognized token 'X'`, so the message can carry review text too.
3. The same parser message was the whole message of six `:json-parse-error`
   errors, two of which reach a log, and of the lookup error of
   `pr-poller/poll-prs`, which #3341 added on main.

## Changes in Detail

1. New namespace `gh-output`, which describes output without quoting it:
   1. `byte-count`, `json-type` (object, array, string, number, boolean,
      null) and `parse-position`, which reads only the line and column
      digits that end the parser's message. They come after any
      `[Source: ...]` part, where releases before 2.16 quote the input, so
      nothing in the input can supply them. Babashka, where pr-poller also
      loads, cannot call the exception's `getLocation`, so the message's
      end is the one source of the position that both runtimes share.
   2. `page-fault`: for `--paginate --slurp` output, the first page that is
      not a list (`{:page i :found type}`) or the first item that is not a
      valid comment (`{:page i :item j :found type}`).
   3. `unreadable` and `parse-failure` build the errors. A parse failure's
      message is `:gh-output/not-json` from the system catalog.
2. Every site that put gh output, or the parser's message, into an error,
   and whether that error reaches a log:
   1. `pr-reviews/parse-json`, a comment list or reviews that are not JSON.
      It carried `{:raw output}` and the parser's message. It reaches
      `:poller/fetch-failed` and `:review/poll-failed`. It now carries
      `{:bytes :line :column}`.
   2. `pr-reviews/read-comments`, comment pages of the wrong shape. It
      carried `{:raw output}` and reaches the same two logs. It now carries
      `:bytes` with `{:found}`, `{:page :found}` or `{:page :item :found}`.
   3. `pr-reviews/parse-reviews`, reviews of the wrong shape. It carried
      `{:raw output}` and reaches `:review/poll-failed`. It now carries
      `:bytes` with `{:reviews type}` or `{:found type}`.
   4. `ci-checks/parse-checks-json`, checks output that is JSON but not an
      array. It carried `{:raw output}` and reaches `:ci/poll-failed`
      through `ci-monitor/poll-ci-status`. It now carries `{:bytes :found}`.
   5. `ci-checks/parse-checks-json`, checks output that is not JSON. It
      carried `{:raw output}` and the parser's message, and reaches the same
      log. It now carries `{:bytes :line :column}`.
   6. `pr-poller/poll-open-prs`, a `:json-parse-error` with the parser's
      message. It reaches `monitor-loop`'s `:loop/poll-prs-failed` warn,
      which logs the error whole, and the stderr line of
      `mf pr review-monitor`, which prints the code and message. The same
      catch took a PR list that is JSON but whose items are not PRs, and
      reported that as a parse failure. JSON that is not a list at all,
      `{}` or `""`, iterated as nothing and read as no open PRs. The list
      is now parsed whole, refused unless it is a list, and its items
      still pass through `normalize-pr`. Either refusal carries
      `:poller/unusable-pr-list` and `{:bytes}`, coded
      `:gh-output-unparseable`, as site 7 tells the two apart.
   7. `pr-poller/poll-prs`, from #3341 on main, merged into this branch: a
      PR lookup whose reply could not be read gave `:gh-output-unparseable`
      with the thrown exception's message and `{:pr-number}`. It has no
      caller yet. Three changes:
      1. The reply is parsed whole (`parse-string-strict`). The lazy parse
         let a top-level list fail later, inside the PR check, so a reply
         that was not JSON could be reported as some other failure.
      2. A reply that is not JSON carries the catalog message and
         `{:pr-number :bytes :line :column}`. A reply that is empty, or JSON
         without a PR's fields, carries `:poller/unusable-pr-reply` and
         `{:pr-number :bytes}`. It said "Schema validation failed" before.
         A parser error is told apart as an `IOException`, which Jackson's
         exceptions are, because Babashka cannot resolve Jackson's own
         class by name and pr-poller loads in the CLI.
      3. Its catch also took Errors and interrupts. They are now thrown on
         through resource-cleanup's `fatal-cause` and `propagate!`, which
         sets the interrupt flag again, so pr-lifecycle now depends on
         resource-cleanup.
      4. A reply whose state is none of OPEN, CLOSED and MERGED quoted the
         state in `:poller/unknown-pr-state`. The message now names only
         the PR, and the data is `{:pr-number :bytes :found}`, with the
         state's JSON type as `:found`.
   8. `github/graphql-query`, `github/reply-to-comment`,
      `github/post-review!` and
      `github-review-threads/parse-review-comment-root-id`, a
      `:json-parse-error` with the parser's message.
      `reply-to-comment`'s error reaches `github-conversation`'s
      `:github/reply-failed` warn, which logs it whole. I did not trace
      every caller of the other three.
   9. `review-scheduler/existing-review-shas`, review pages that are not
      JSON, a `:json-parse-error` with the parser's message (found in
      review). Its one caller, `mf pr review-monitor`, treats any error as
      no prior reviews and does not log it. It now carries the catalog
      message and `{:bytes :line :column}`. JSON that is not a list of
      review objects was iterated as whatever it parsed to: an object's
      entries, a string's characters, a list's numbers. Each read as no
      marked review, so the scheduler could review again. It is now
      refused before any review is read, with
      `:review/unusable-review-list` and `{:bytes}`. The pages are joined
      into one list before parsing, and both errors describe that joined
      text, its size and the position in it.
   10. Sites 6, 8 and 9 keep the `:json-parse-error` code and now carry the
      catalog message and `{:bytes :line :column}`.
   11. Left as they are: `merge/check-review-status` and
      `merge/check-branch-status` return `:raw output` in ok results.
      `merge-orchestration` reads the branch status's `:raw` to resolve
      conflicts, and neither result is logged.
   12. `ci-checks/get-pr-status` also returns `{:raw output}` in an ok
      result. It has no caller outside its tests, so under no-dead-code
      (008) it should go. Its removal is a separate PR after this one.
3. Logs. `pr-poller`'s `:poller/fetch-failed`, `ci-monitor`'s
   `:ci/poll-failed` and `review-monitor`'s `:review/poll-failed` now log
   `(select-keys error [:code :message])`, so data an error carries no
   longer reaches the log. The first two messages moved from inline English
   to the system catalog (`:poller/fetch-failed`, `:ci/poll-failed`), with
   their text unchanged.
4. Four other warns still log an error whole:
   `monitor-loop`'s `:loop/poll-prs-failed`,
   `github-conversation`'s `:github/reply-failed`, and
   `github-conversation-resolution`'s `:github/thread-id-failed` and
   `:github/resolution-failed`. After this change none of those errors
   carries gh's output. Each log writes one of these shapes:
   1. A failed gh command (`:gh-command-failed`): the code, gh's stderr as
      the message, and as data the exit code and the command. For
      `reply-to-comment` the command holds the reply text miniforge
      posted. For a GraphQL call it holds the query and its variables.
   2. Output the parser refused (`:json-parse-error`): the code, the
      catalog message, and `{:bytes :line :column}`.
   3. gh that could not start (`:gh-exception`): the code and the
      exception's message.
   4. A GraphQL response with errors (`:graphql-error`, behind the
      two resolution warns): the code, and GitHub's error list as the
      message and as data.
5. `ci_monitor_test`'s unparseable-output test asserted `:raw` in the error
   data. It now asserts the data is `{:bytes 25 :line 1}` with column 1 or
   4 (item 7), and is
   renamed `test-unparseable-checks-output-is-an-error-not-no-checks`, with
   a "given … → …" description (testing/standards.mdc).
6. Known limits. In `poll-prs`, a `throw+` of a value that is not a
   Throwable reaches the catch inside slingshot's wrapper, which has no
   fatal cause and is not an `IOException`. So it is reported as
   `:poller/unusable-pr-reply`, not thrown on. Nothing in the reply's read
   throws such a value today: the parse throws Jackson's `IOException`s,
   and `schema/validate` throws `ex-info`.
7. Jackson releases put the column in different places. 2.21.2, on the dev
   classpath, gives where the bad token starts. 2.18.2, on the project's,
   gives where it stopped reading, just past the token's end. The tests
   accept either and check the rest of the data exactly.

## Testing Plan

1. New `gh_output_test.clj`, eight tests. Each uses a marker string,
   `SecretReviewText7f3a`, in place of review text:
   1. Comments the parser refuses give `:gh-output-unparseable` with the
      catalog message, `{:bytes 34}` and line 1 with a column at the marker
      (Changes in Detail, item 7). Checks output
      gives the same from ci-checks. A PR list gives `:json-parse-error`
      with `:bytes`. A PR lookup through `poll-prs` gives
      `:gh-output-unparseable` with
      `{:pr-number 7 :bytes 34}` and the same position, and one whose JSON
      holds the marker as a title but is not a PR gives
      `:poller/unusable-pr-reply` with `{:pr-number 7 :bytes}`. Review
      pages the parser refuses give `:json-parse-error` with
      `{:bytes 34}` and the same position from `existing-review-shas`. None of
      the six errors contains the marker.
   2. JSON of the wrong shape names where and what: a page that is an
      object (`{:page 1 :found "object"}`), a page item that is a string
      (`{:page 0 :item 0 :found "string"}`), reviews that are a string
      (`{:reviews "string"}`), and checks that are an object
      (`{:found "object"}`). A PR list whose one item holds the marker as
      a title gives `:poller/unusable-pr-list` with `{:bytes}`. A PR
      lookup whose state is the marker gives the catalog's unknown-state
      message and `{:pr-number 7 :bytes :found "string"}`. A PR list of
      `{}` or `""` gives `:poller/unusable-pr-list`, not an empty list.
      Review output that is an object or a string holding the marker,
      `[1,2]` or `7` gives `:review/unusable-review-list` with its size.
      Two review pages whose second is not JSON give the size of the
      joined pages and a position within it. None of the errors contains
      the marker.
   3. A poll whose comments the parser refuses writes one
      `:poller/fetch-failed` warn holding only `{:code :message}`. No
      captured log entry contains the marker.
   4. When an error carries the marker in its data, review-monitor's and
      ci-monitor's warns log the code and message only, without the marker.
   5. The helpers: UTF-8 byte length, only the position at the end of a
      message whose quoted source holds another, no position from a
      message that ends with a byte offset, no position from a message without
      one, and the JSON type names.
   6. `poll-prs` throws on an Error raised while reading a reply, and an
      interrupt with the thread's flag set.
   7. Site 8: `graphql-query`, `reply-to-comment`, `post-review!` and
      `get-thread-id`, which reads the root comment through
      `parse-review-comment-root-id`, each given a reply the parser
      refuses, give `:json-parse-error` with the catalog message and
      `{:bytes 30}` and line 1 with a column at the marker, without the
      marker. The reply's top
      level is an object, as GitHub's are for these calls. These readers
      use the lazy parse, which reads a top-level array only as far as it
      is used, so an array does not reach the parse failure.
   8. `github-conversation/link-fix-pr-to-comment` given such a reply
      returns `:reply-failed`, and its `:github/reply-failed` warn carries
      `:json-parse-error`. Neither holds the marker.
2. `ci_monitor_test`'s unparseable-output test now expects
   `{:bytes 25 :line 1}` with column 1 or 4. `pr_poller_test`'s poll-prs
   test, from #3341, now checks that an unreadable reply's data names PR 2 and holds
   nothing but the PR number, the byte count, the position and the type
   found.
3. Run through the shared JVM lock: the new namespace and 15 neighbours
   (github-conversation, github, review-scheduler, responder-fix-diff,
   pr-reviews, review-poll, review-monitor, ci-monitor, ci-checks-gh,
   pr-poller, monitor-state-persistence, fetch-actionable-comments-result,
   responder, merge, and the CLI's pr-policy-respond), on this branch with
   main merged, on two classpaths:
   1. The miniforge project's, which CI tests and the CLI is built from,
      with Jackson 2.18.2: 207 tests, 729 assertions, 0 failures, and the
      mutants below.
   2. The dev classpath, with Jackson 2.21.2: 207 tests, 729 assertions,
      0 failures.
   3. The new tests take under 10 ms each.
4. Mutants, run on the project's classpath, each written to disk, run,
   and restored. All 30 were killed:
   1. `:raw output` and the parser's message put back in pr-reviews'
      parse failure.
   2. The parser's message alone put back there.
   3. `:raw output` and the parser's message put back in ci-checks.
   4. `:raw output` added to every error the helper builds.
   5. The parser's message put back in `poll-open-prs`.
   6. The poller logging the whole error.
   7. review-monitor logging whole errors.
   8. ci-monitor logging the whole error.
   9. The page index dropped from a page fault.
   10. The position dropped from a parse failure.
   11. The parser's message put back in `poll-prs`.
   12. The PR number dropped from `poll-prs`' error.
   13. `poll-prs` turning an Error or interrupt into an error result.
   14. `poll-prs` throwing an interrupt without setting the flag again.
   15. A reply that is not a PR described as one that is not JSON.
   16. The lazy parse put back in `poll-prs`.
   17. A PR list that is not of PRs described as one that is not JSON.
   18. The unknown state's text put in its data.
   19. The unknown state's type dropped.
   20. The parser's message put back in `existing-review-shas`.
   21. A review list that is not a list described as one that is not
       JSON.
   22. A PR list that is not a list read as no PRs.
   23. Review output that is not a list of reviews read as no reviews.
   24. Review output that is a list of non-reviews read as no reviews.
   25. The errors for review pages describing the output before the
       pages are joined.
   26. The parser's message put back in `graphql-query`.
   27. The parser's message put back in `reply-to-comment`.
   28. The parser's message put back in `post-review!`.
   29. The parser's message put back in `parse-review-comment-root-id`.
   30. The position read from the last match anywhere in the message, not
       from its end.
5. After the mutants were restored, the same run had 0 failures.
6. The runner replaced `babashka.process` `sh`, `shell` and `process`
   with a stand-in that answers any `gh` call with exit 1 and records it.
   The tests made 0 such calls.
7. clj-kondo: 0 errors and 0 warnings on the 12 changed Clojure files.
   stratum-lint passes on them.

## Deployment Plan

No migration. Errors from unreadable gh output carry `:bytes` and position
or shape keys instead of `:raw`. Nothing outside the tests read `:raw` from
an error.

## Related Issues/PRs

1. #3321 and #3322 added the `pr-reviews` errors; #3345 routed them to the
   poller's log.
2. #3360 (merged) and the fetch-pr-diff fix touch the same component but
   none of these files.
3. A separate PR removes `ci-checks/get-pr-status` (item 12 above).
4. #3341 added `pr-poller/poll-prs` (site 7) on main; main is merged into
   this branch.

## Checklist

1. No error built from what gh printed on stdout carries it, its PR
   state included, except that a GraphQL error carries GitHub's error
   list (Changes in Detail, item 4.4). A failed command's stderr stays its
   message (Changes in Detail, item 4).
2. No parse error of gh output carries the JSON parser's message. Its
   position comes only from the end of that message, after any quoted
   source.
3. The three monitors log an error's code and message only.
4. A marker in malformed output appears in neither the error nor the log.
5. New Clojure files carry the Apache 2.0 header.
