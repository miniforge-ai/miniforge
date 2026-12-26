<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# feat(cli): check out and push a PR with git hooks off

**Branch:** `mf/create-aiminiforgeclimaincommandspr-chec-bd26ad8c`
**Base:** `main`

## Overview

A new namespace, `pr-checkout`, checks out a PR and pushes from it without
running any hook the PR brings. It is the first of three PRs for #3059. The next
two move `mf pr respond` and `mf pr policy-respond` to it, so nothing calls it
yet.

Miniforge wrote this PR from `work/pr-checkout-hooks-off.spec.edn`. The review
of it changed most of the code (see Changes in Detail).

## Motivation

Both commands run `gh pr checkout` in the operator's checkout. When the
repository sets `core.hooksPath` to a relative path, git takes the hooks from the
working tree, so a PR that adds a hook file runs its own code on the operator's
machine. `mf pr respond` then runs `git push`, which runs the PR's `pre-push`
hook.

## Changes in Detail

| File | Change |
|------|--------|
| `cli/main/commands/pr_checkout.clj` | `checkout-pr!`, `push!` and `gh-pr-cross-repository`. |
| `cli/messages/en-US.edn` | Three messages. |
| `pr_checkout_fixture.clj`, `pr_checkout_integration_test.clj` | Tests against a real bare origin and a clone of it. |
| `work/pr-checkout-hooks-off.spec.edn` | The spec. The last of the three PRs files it under `work/done/`. |

`checkout-pr!` fetches `refs/pull/<n>/head` into the branch's remote-tracking
ref, makes the local branch or fast-forwards it, and sets its upstream. Every git
command starts with pr-lifecycle's `hooks-disabled-git-args`. gh only answers
questions.

The review changed these things in what Miniforge wrote:

1. A local branch behind the PR was moved with `git update-ref`. When that branch
   was the one checked out, its files stayed old, and git showed the PR's changes
   as staged reversals, which the next commit would have taken in. The branch is
   now checked out and merged with `--ff-only`.
2. A failure said only that the checkout failed. It now prints git's or gh's own
   error.
3. The tests build repositories and take over 100 ms each, so they moved to the
   integration tests. They cover the two cases above, a force-pushed PR, a local
   edit in the way, and gh's answers.

## Known limits

1. A fork's PR has no branch on origin, so `checkout-pr!` must not get one.
   `mf pr respond` refuses it first, and the third PR has `mf pr policy-respond`
   do the same.
2. `git fetch` and `git push` use the operator's git credentials for origin, where
   `gh pr checkout` could use gh's.

## Testing Plan

1. `pr_checkout_integration_test`: 7 tests, 39 assertions, pass under Babashka.
   CI runs them on the JVM.
2. Nine breakages each fail a test: hooks left on, the branch moved without a
   merge, a branch ahead not told apart, no upstream, a fetch that refuses a
   force-pushed PR, git's error not printed, a missing directory that throws, a
   failed command taken for done, and gh's answer misread.
3. Against the code Miniforge wrote, 8 of the assertions fail.

## Deployment Plan

None. No command uses the namespace until the next two PRs.

## Related Issues/PRs

1. #3059 is the issue.
2. #3441 has the implementer look for a failure's cause first. The run that wrote
   this PR needed five implement attempts, and two of them fixed a wrong cause.

## Checklist

- [x] Adversarial review of the full diff
- [x] Rules review against `standards/miniforge`
- [x] Tests added, and each seen to fail on a breakage
