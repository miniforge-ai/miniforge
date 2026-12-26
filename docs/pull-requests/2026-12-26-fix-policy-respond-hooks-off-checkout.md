<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# fix(cli): mf pr policy-respond checks out with git hooks off

**Branch:** `fix/policy-respond-hooks-off-checkout`
**Base:** `mf/wire-prclj-to-use-the-new-pr-checkout-na-ae7c5ba9` (#3465), then `main`

## Overview

`mf pr policy-respond <url>` now checks out the PR through `pr-checkout`, which runs
git with hooks off, and refuses a fork's PR. Third of three PRs for #3059.

Miniforge's dogfood run began this change from `work/pr-checkout-hooks-off.spec.edn`.
The run was stopped when it kept relabelling the file's layers, which cannot bring it
under the limit, and the change was finished by hand. #3473 fixes the cause of that
loop.

## Motivation

The command ran `gh pr checkout` in the operator's checkout. With a relative
`core.hooksPath`, git then ran hook files the PR brought. The command also pushes
its fixes to the PR's branch, and it did not check that the branch is in this
repository.

## Changes in Detail

| File | Change |
|------|--------|
| `cli/main/commands/pr_policy_respond.clj` | Its own `checkout-pr!` is gone. A new step asks gh about the PR's head, refuses a fork's PR and one gh cannot tell about, and passes the head to `pr-checkout`. |
| `messages/en-US.edn` | Two refusals. The checkout messages no longer name `gh pr checkout`. |
| `pr_policy_respond_test.clj` | Covers the refusals, the arguments of the checkout, the repository gh asks about, a failed checkout, the summary's commit, and a step that throws. |
| `typed_defaults_test.clj` | Its test of the summary's commit moves to the file above. |
| `work/` | The spec moves to `work/done/`. |

The file had four layers, and the limit is three. The commit text is now part of
`print-summary!`, which takes one layer out.

The outer catch is now slingshot's `try+` (rule 211). As before, a JVM `Error` is
thrown on.

gh reads and answers the comments in the repository of the PR's URL, through the
`in-repository-of` of #3465. With `GH_REPO` or `GH_HOST` naming another repository,
the command would otherwise check out one PR and answer the comments of another. The
checkout runs through it too, so an inherited `GIT_DIR` or `GIT_WORK_TREE` does not
point it, or its check for configured hooks, at another directory.

## Known limits

The fixes between the checkout and the push run in this checkout, as they did. That
is why the command refuses a fork's PR.

The push after the fixes is `pr-lifecycle`'s and already runs with hooks off. What
it does with hooks defined in git config, and with `push.default`, belongs to #2944.

## Testing Plan

1. `pr_policy_respond_test` (5 tests, 22 assertions) and `typed_defaults_test` pass
   under Babashka. CI runs them on the JVM.
2. Fifteen deliberate breakages of the command each fail a test.
3. #3458 tests the checkout itself against real repositories, with a PR that brings
   a hook.

## Deployment Plan

None.

## Related Issues/PRs

1. #3059 is the issue. This closes it once #3458 and #3465 are in.
2. #3465 is the PR this one builds on.

## Checklist

- [x] Adversarial review of the full diff
- [x] Rules review against `standards/miniforge`
- [x] Tests added
