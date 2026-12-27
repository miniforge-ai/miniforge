<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(pr-lifecycle): count a review as done only when the monitor's login posted it

## Overview

`pr review-monitor` skips a PR whose head already has one of its
standards reviews. It now counts a review as one of its own only when the
review carries the review marker and was posted by the login the monitor
posts as. That login is `--reviewer` when given, else the login gh is
authenticated as. With neither, the monitor exits 1 before it lists any PR.

## Changes in Detail

1. `review-scheduler/existing-review-shas` takes a third argument,
   `reviewer`. A review counts when its body has `github/review-marker` and
   `posted-by?` holds: the review's `user.login` equals `reviewer`,
   ignoring case one character at a time (`String/equalsIgnoreCase`), as
   GitHub treats logins, whatever the JVM locale. A nil `reviewer` matches no
   review.
2. `pr review-monitor`:
   1. New `--reviewer <login>` flag. A bare `--reviewer`, or a login
      that is blank or holds whitespace, is a parse error (exit 2):
      `:coerce :string` and `:validate login?`. The login must be
      the one the reviews are posted as: any other login counts none of
      the monitor's reviews, so the monitor reviews each head again on
      every pass.
   2. `reviewer-login` picks `--reviewer`, else
      `pr-lifecycle/current-github-login` (`gh api user`).
   3. With neither, the command prints the
      `:anomalies.review-monitor/reviewer-unknown` refusal
      (`:pr/review-monitor-reviewer-unknown`) and exits 1, after the
      repo, author and standards checks and before any PR is listed. The
      message says to pass `--reviewer`, and `--reviewer
      '<app-slug>[bot]'`, quoted for the shell, with a GitHub App
      installation token, for which `gh api user` gives no login. A user
      access token posts as the user, which `gh api user` returns.
   4. `run-pass!` and `existing-shas-by-pr` pass the login to
      `existing-review-shas`.
3. The `review-marker` docstrings in github.clj and interface.clj now say
   what counts: the marker and the posting login. The old text said
   GitHub gives no stable identity for reviews posted with a personal
   access token; a review's `user.login` is that identity.
4. A failed review lookup still counts as no reviews, so the PR is
   reviewed again, as before.

## Testing Plan

1. `review-scheduler-test/existing-review-shas-filters-by-marker`: marker
   reviews from the reviewer and from another login; only the reviewer's
   count, matched ignoring case, also under the tr-TR default locale, and
   a nil reviewer counts none.
2. New `pr-review-monitor-reviewer-test`: `--reviewer` wins over the gh
   login; with no flag the gh login is used; with neither the command
   exits 1, naming `--reviewer`, before it lists any PR. When the
   login's review is at the head, no review starts: the base-ref lookup
   that begins one is stubbed and counted.
3. `main-parse-errors-test`, against the spec `-main` dispatches
   `pr review-monitor` with: in
   `test-a-reviewer-flag-without-a-login-is-refused`, a bare `--reviewer`
   is refused as a value that does not coerce, and a blank, all-space or
   space-holding one by the validation; in `test-a-numeric-reviewer-login-stays-a-string`,
   `--reviewer 1234` parses as the string `"1234"`. `-main` answers either
   refusal through `parse-errors/handle-parse-error!`, which exits 2.
4. The existing tests that call `existing-review-shas` or run the monitor
   pass a login or stub `current-github-login`.
5. Each of these mutants fails at least one of the tests above:
   1. `existing-review-shas` ignores the login.
   2. Logins compared with case.
   3. A nil reviewer matches every review.
   4. `--reviewer` ignored in favour of the gh login.
   5. No refusal when no login is known.
   6. The author's login passed in place of the reviewer's.
   7. `--reviewer` without `:coerce :string`.
   8. `--reviewer` without `:validate login?`.
   9. `posted-by?` folding case with `str/lower-case`, which follows the
      JVM locale.
   10. `login?` accepting any non-blank string, whitespace included.
   11. The pass treating every head as unreviewed.

## Deployment Plan

An operator whose gh is authenticated as a user needs no change: the
monitor counts that user's marker reviews, and so does a GitHub App user
access token, which posts as the user. A setup that posts with an App
installation token passes `--reviewer '<app-slug>[bot]'`. Reviews posted
before this change under that login still count; reviews under any other
login do not, so their PRs are reviewed once more.

## Related Issues/PRs

1. #818 shipped the `pr review --post` flow that the monitor runs.
2. #3392 changed how `existing-review-shas` reports gh output it cannot
   read; those tests now pass the login.
