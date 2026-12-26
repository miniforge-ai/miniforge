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
| `cli/main/commands/pr_checkout.clj` | `checkout-pr!`, `push!`, `gh-pr-cross-repository` and `gh-pr-head-branch`. |
| `cli/main/commands/pr_checkout/command.clj` | Runs git with hooks off, and gh, and prints their errors. |
| `cli/messages/en-US.edn` | Five messages. |
| `pr_checkout_fixture.clj`, `pr_checkout_integration_test.clj` | Tests against a real bare origin and a clone of it. |
| `work/pr-checkout-hooks-off.spec.edn` | The spec. The last of the three PRs files it under `work/done/`. |

`checkout-pr!` fetches `refs/pull/<n>/head` and origin's branch, makes the local
branch or fast-forwards it, and sets its upstream. `push!` pushes that branch to
origin's branch of the same name, by full name. gh only answers questions.

Both refuse, and say why, in these cases:

1. The repository's own config defines a hook. Git 2.54 and later run those even
   with `core.hooksPath` off.
2. A fetch or push URL of origin is not the repository in the PR's URL.

`checkout-pr!` also refuses when origin's branch is not at the PR's head, as for a
fork's PR or a branch made anew after a merge.

The review changed these things in what Miniforge wrote:

1. A local branch behind the PR was moved with `git update-ref`. When that branch
   was the one checked out, its files stayed old, and git showed the PR's changes
   as staged reversals, which the next commit would have taken in. The branch is
   now checked out and merged with `--ff-only`.
2. A failure said only that the checkout failed. It now prints git's or gh's own
   error.
3. `git push` followed the user's defaults, so with `remote.pushDefault` it went to
   another remote.
4. gh and git could look at different repositories. gh now gets the repository from
   the PR's URL, and origin must be that one.
5. An inherited `GIT_DIR` could point git elsewhere. Commands now start from
   `release/local-git-env`.
6. The PR's head was written over the ref for origin's branch. That ref now only
   takes origin's branch.
7. The tests build repositories and take about a second each, so they moved to the
   integration tests.

## Known limits

1. When origin is the operator's fork, the commands refuse the PR, where
   `gh pr checkout` found the right remote.
2. A hook in the operator's global git config still runs. That config is theirs, not
   the PR's, and `release/config-hooks-failure` leaves it alone everywhere.
3. `git fetch` and `git push` use the operator's git credentials for origin, where
   `gh pr checkout` could use gh's.

## Testing Plan

1. `pr_checkout_integration_test`: 9 tests, 80 assertions, pass under Babashka.
   CI runs them on the JVM.
2. Nineteen breakages each fail a test. They include hooks left on for the fetch
   alone, each refusal left out, a plain push, the inherited environment, the
   branch moved without a merge, and an error not printed.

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
