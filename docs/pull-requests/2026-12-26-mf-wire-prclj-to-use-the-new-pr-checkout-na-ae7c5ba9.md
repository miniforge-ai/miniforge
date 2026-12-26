<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# fix(cli): mf pr respond checks out and pushes with git hooks off

**Branch:** `mf/wire-prclj-to-use-the-new-pr-checkout-na-ae7c5ba9`
**Base:** `main`

## Overview

`mf pr respond <url>` now checks out the PR and pushes through `pr-checkout`,
which runs git with hooks off. Second of three PRs for #3059. `checkout-pr!` also
refuses a branch whose name git would read as an option.

Miniforge wrote this PR from the spec `pr-checkout-hooks-off.spec.edn`. The review
changed six things (see Changes in Detail).

## Motivation

The command ran `gh pr checkout` and a plain `git push` in the operator's
checkout. With a relative `core.hooksPath`, both ran hook files the PR brought.

## Changes in Detail

| File | Change |
|------|--------|
| `cli/main/commands/pr.clj` | Its own `checkout-pr!`, `push!` and `gh-pr-cross-repository` are gone, and it asks gh once about the PR's head. `pr-respond-cmd` calls `pr-checkout`. |
| `cli/main/commands/pr_checkout.clj` | `in-repository-of` has the gh commands of a call ask about the PR's repository. `checkout-pr!` refuses a branch whose name starts with a dash before it runs git. |
| `messages/en-US.edn` | The reason for that refusal. |
| `pr_respond_test.clj`, `execution_mode_test.clj` | They stub `pr-checkout`. |
| `pr_checkout_integration_test.clj` | A test of the refusal. |
| `pr_lifecycle/github_review_threads.clj` | The repository of the review threads comes from `git remote get-url origin`, not from the raw `remote.origin.url`. Its parser takes each form of a GitHub URL that `pr-checkout` accepts, such as `GitHub.com` or `git@github.com:/o/r`. |
| `github_review_threads_integration_test.clj` | New: that look-up with an origin whose URL git rewrites. |

`pr-respond-cmd` moves up a layer in the file, since it no longer calls another
function of that layer. Its body changes only where it calls `pr-checkout`, which
takes the PR as `parse-pr-url` returns it.

The review changed these things in what Miniforge wrote:

1. The head branch look-up was a function inside `pr-respond-cmd`, and the PR for
   `mf pr policy-respond` has its own copy. #3458 now has the one both use, and it
   prints gh's error.
2. The tests checked that a checkout was asked for, not where or for which PR.
   They now check the arguments.
3. No test covered the push. One now checks that a successful run pushes through
   `pr-checkout`, and that a failed checkout does not push.
4. The checkout goes by the PR's URL, but gh, which reads and answers the comments,
   went by `GH_REPO`, `GH_HOST` and the remotes. With those naming another
   repository, the command could have answered that one's PR of the same number. gh
   now gets the repository from the URL too, and an inherited `GIT_DIR` is left out,
   as the catalog commands do it. The checkout, with its check for configured hooks,
   runs under the same settings.
5. The checkout gives git the branch by its short name. Git's own commands do not
   make a branch whose name starts with a dash, but a push can. `git checkout` would
   take such a name for an option.
6. The checkout goes by origin's URL after the URL rules in git's config
   (`insteadOf`), but the look-up of a comment's thread went by the URL as written.
   With an origin like `gh:o/r`, the comment was answered and its thread stayed open.
   Both now go by the URL after the rules.

## Known limits

The fix run between the checkout and the push works in this checkout and uses its
content, such as the lint commands its `.miniforge/config.edn` declares. That is
why the command refuses a fork's PR.

## Testing Plan

1. `pr_respond_test` and `execution_mode_test` pass under Babashka: 5 tests, 23
   assertions. So do `github_test`, with a new test of the forms of a GitHub URL, and
   the new look-up test. Both new tests fail on the old look-up. CI runs them on the
   JVM.
2. All 17 tests of `pr_checkout_integration_test` pass on the merge with `main`. They
   check out and push against real local repositories.
3. The new one, `test-a-branch-that-git-reads-as-an-option-is-refused`, fails without
   the refusal.
4. 18 deliberate breakages each fail a test: 14 of the wiring and 4 of the refusal.

## Deployment Plan

None.

## Related Issues/PRs

1. #3059 is the issue. `mf pr policy-respond` follows in the third PR.
2. #3458 added `pr-checkout`, and #3491 made its checks stricter.

## Checklist

- [x] Adversarial review of the full diff
- [x] Rules review against `standards/miniforge`
- [x] Tests added
