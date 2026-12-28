<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(cli): pr review reviews a PR by URL in a worktree, against the operator's rules

## Overview

`mf pr review <url>` ran `gh pr checkout` in the working directory and reviewed that directory. Every rule
source named by a relative path, the default `standards/miniforge` included, was then read from the PR's own
tree, so a PR could change the rules it is reviewed against. #2958 and #2978 made the review refuse such a
PR. That left a legitimate standards change, or a submodule re-pin, unreviewable in the URL flow (#2924).

This PR takes option 1 of #2924. The URL flow fetches the PR's head into a temporary worktree
(`pr-lifecycle/with-pr-worktree`, as `pr review-monitor` already does) and reviews it there. The operator's
checkout is not switched, so rule paths resolve against it, not against the PR.

`with-pr-worktree` now runs its git commands with hooks off. A relative `core.hooksPath` names a directory in a
working tree, so a hook there can be PR content (#3059).

## Motivation

Issue #2924: a PR can weaken the rules it is reviewed against. The refusal from #2978 stops that, but it
also stops the review of any PR that changes its standards.

## Layer

Adapter: the `cli` base, plus one infrastructure change in the `pr-lifecycle` component that the new URL flow
depends on (`with-pr-worktree` runs no hook). Base branch: `main`.

## Changes in Detail

1. `pr.clj`, `pr-review-cmd`, URL flow:
   1. `gh-pr-head-sha` reads the PR's head commit with `gh pr view --json headRefOid`.
   2. `pr-lifecycle/with-pr-worktree` fetches `refs/pull/<n>/head` from `origin`, adds a detached worktree at
      that commit, runs the review in it, and removes it. `checkout-pr!` is no longer called here; `pr
      respond` still uses it, since it pushes from the checkout.
   3. The review gets `:rules-repo`, the operator's checkout (`working-dir`).
   4. A failed head lookup, or a worktree that cannot be made, prints a catalog message and exits 1
      (`:pr/review-head-failed`, `:pr/review-worktree-failed`). A review that returns an anomaly exits 1, as
      before.
2. `pr_review.clj`, `run-pr-review!`: new option `:rules-repo`, default `repo-path`. The check that refuses
   rules the PR changes (`rule-source/pr-rules-refusal`) runs against that checkout. The URL flow passes the
   operator's checkout, so the review is still refused when that checkout changes its rules against the base,
   as when it is on the PR's branch.
3. Docstrings of `pr-review-cmd`, `run-pr-review!` and the `rule-source` namespace now describe the worktree.
4. `review_scheduler.clj`, `git-sh`: every git command `with-pr-worktree` runs (fetch, `worktree add`,
   `worktree remove`) gets `-c core.hooksPath=/dev/null` (`policy-eval.git-dir/hooks-disabled-args`). On git
   2.48.1, `worktree add` ran a `post-checkout` hook from the operator's checkout under a relative
   `core.hooksPath`, and `fetch` ran a `reference-transaction` hook from it. `pr review-monitor` gets the same.
5. `review_scheduler.clj`, `with-pr-worktree`: each call's worktree is `mf-review-<sha>-<uuid>` under the temp
   directory, not `mf-review-<sha>`, and the step that first removed a worktree at that path is gone. The URL
   flow shares the helper with `pr review-monitor`, so on one SHA the start or the cleanup of either removed
   the other's checkout (Copilot's review of 238e64c39).

## Behavior Changes

1. `mf pr review <url>` leaves the working directory on the branch it was on. It used to leave it on the PR
   branch, so the next review started in that PR's tree.
2. A PR that changes its own standards or pack can be reviewed by URL, against the operator's rules. #2978
   refused it.
3. The URL flow needs `origin` to serve `refs/pull/<n>/head`, as GitHub does. A failure exits 1 with
   `:pr/review-worktree-failed`.
4. No git hook runs while `pr review <url>` or `pr review-monitor` fetches and checks out a PR.
5. Two reviews of one SHA at once, as `pr review <url>` during `pr review-monitor`, each keep their own
   worktree.

## Known Limits

1. The rules are the operator's checkout's, not the base ref's tree (option 3 of #2924). An operator on
   another branch reviews against that branch's rules, and is refused when that branch changes them against
   the base.
2. When `origin` is a fork and the PR lives on another remote, the fetch fails and the review exits 1. `gh pr
   checkout` resolved remotes itself. `pr review-monitor` has the same limit.
3. `with-pr-worktree` runs git with the inherited environment. Run from a git hook, which exports `GIT_DIR`,
   its git commands act on the hook's repository. The monitor has the same limit; `rule-source` strips these
   variables for its own git commands.
4. `with-pr-worktree` leaves the ref `refs/miniforge-review/pr-<n>` in the operator's repository, as the
   monitor does.
5. `pr review-monitor` does not pass `:rules-repo`, so its rules, read from the operator's checkout, are not
   checked against the base. That predates this PR.
6. `pr respond` and `pr policy-respond` still run `gh pr checkout`, which runs the repo's hooks (#3059).
7. A review killed before its cleanup leaves its worktree directory and the repository's entry for it. No
   later run removes them, as the next run of the same SHA used to.

## Testing Plan

`pr_review_url_test.clj`, on a real repository with a bare `origin` holding `refs/pull/7/head` (gh and the
scan stubbed, git run):

1. From a checkout on the base, the PR's head is reviewed: the scan runs in a repo whose HEAD is the PR's
   head and whose `rules/a.mdc` is the PR's loosened rule, but it is given the base's rule from the operator's
   checkout. The operator's HEAD is unchanged afterwards, and the worktree is gone.
2. From a checkout on the PR's head, whose rules the PR changed, the review is refused and nothing is
   scanned.

`pr_worktree_hooks_test.clj`, on a real repository with a bare `origin` holding `refs/pull/7/head`:

1. With `core.hooksPath` set to `.githooks`, the operator's checkout and the PR's head each hold a
   `post-checkout` that writes a marker. `with-pr-worktree` checks the head out, the PR's hook included, and
   the marker is never written.
2. A review of the PR's head run inside another of the same head gets its own worktree: the outer one is still
   there when the inner ends, and both are removed afterwards.

`pr_review_test.clj`, with the worktree stubbed (`rule-source-fixtures/url-flow`):

1. A failed head lookup, a failed base-ref lookup and a worktree that cannot be made each exit 1 with their
   message, and nothing is reviewed.
2. A pack replaced with nil between the command's check and the review exits 1, and nothing is scanned.
3. A scan that refused a rule exits 1 by URL, and a passing one exits 0.

### Results

The full `cli` test suite (118 namespaces), plus `pr-lifecycle`'s `review-scheduler-test` and
`pr-worktree-hooks-test`: 790 tests, 3236 assertions, 1 failure, 0 errors. The failure was
`serve-consumes-with-its-real-consumer-test` in `operator-serve-test`: the serve's consumer did not start within the
test's 30-second wait while other JVM jobs shared the machine. That namespace runs no code this PR changes (the PR
only adds two keys to the message catalog it reads), and it passed when run alone on the same head: 10 tests, 57
assertions, 0 failures.

### Mutants

Each mutant was applied in memory and `pr-review-url-test`, `pr-review-test`, `rule-source-test`,
`default-standards-test` and `pr-worktree-hooks-test` were run (baseline: 36 tests, 236 assertions, all passing). Each
was killed:

1. W1, the review runs in the working directory, not the worktree: 1 failure.
2. W2, the operator checkout is not passed as the rules repo: 3 failures.
3. W3, a failed head lookup is not refused: 3 failures.
4. W4, a worktree that cannot be made is not refused: 2 failures.
5. W5, a refused review in the worktree exits 0: 3 failures.
6. W6, the rules repo has no default: 9 failures, 17 errors.
7. W7, with-pr-worktree runs git with the repo hooks: 1 failure.
8. W8, two reviews of one SHA share one worktree path: 2 failures.

## Deployment Plan

None.

## Related Issues/PRs

1. Closes #2924.
2. #2958, #2978: the refusals this PR keeps for the operator's checkout.
3. #3059: PR hooks under a relative `core.hooksPath`. This PR covers the review flows; `pr respond` and `pr
   policy-respond` stay open there.

## Checklist

- [x] The URL flow reviews the PR in a worktree and does not switch the operator's checkout
- [x] Rule paths resolve against the operator's checkout
- [x] Rules the operator's checkout changes against the base are still refused
- [x] Head lookup and worktree failures exit 1 with catalog messages
- [x] `with-pr-worktree` runs no git hook
- [x] One mutant per check, each killed
