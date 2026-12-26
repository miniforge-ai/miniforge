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

Miniforge wrote this PR from a spec, `pr-checkout-hooks-off.spec.edn`, which the
last of the three PRs adds under `work/done/`. The review changed most of the code
(see Changes in Detail).

## Motivation

Both commands run `gh pr checkout` in the operator's checkout. When the
repository sets `core.hooksPath` to a relative path, git takes the hooks from the
working tree, so a PR that adds a hook file runs its own code on the operator's
machine. `mf pr respond` then runs `git push`, which runs the PR's `pre-push`
hook.

## Changes in Detail

| File | Change |
|------|--------|
| `cli/main/commands/pr_checkout.clj` | `gh-pr-head`, `checkout-pr!` and `push!`. |
| `cli/main/commands/pr_checkout/command.clj` | Runs git with hooks off, and gh, prints their errors, and checks git's config. |
| `cli/messages/en-US.edn` | Nine messages. |
| `pr_checkout_fixture.clj`, `pr_checkout_integration_test.clj` | Tests against a real bare origin and a clone of it. |

`gh-pr-head` asks gh once for the PR's branch, its commit, and whether it is a
fork's. `checkout-pr!` fetches origin's branch, which moves no ref, checks with
`git ls-remote` that it is at that commit, and checks that commit out with no branch.
`git fetch . <commit>:refs/heads/<branch>` then makes the local branch or moves it
forward. Git refuses that when the branch would lose a commit, or when any work tree
has it checked out. Last, the command checks the branch out, checks that it is at the
PR's commit, and sets its upstream. It does not use `git merge`, since the user's
config can make that squash or commit.

`push!` pushes that branch to origin's branch of the same name, by full name. It
pushes to a remote that exists for that one command and has origin's URL: after a
push to `origin` by name, git also moves any ref that the config maps the branch to,
a local branch included.

Both refuse, and say why, in these cases:

1. The repository's own config defines a hook. Git 2.54 and later run those even
   with `core.hooksPath` off.
2. Git reads config from a file in the work tree, or an include names one, even one
   that is not there yet or whose condition does not hold. A PR can change that file,
   and with it the programs git runs.
3. A fetch or push URL of origin is not the PR's repository on github.com. `push!`
   also refuses when a URL rule in the config would still send the push elsewhere.

`checkout-pr!` also refuses a fork's PR, one whose head is not where origin's branch
is, as for a branch made anew after a merge, and one when the local branch has a
commit the PR lacks. It never overwrites a file in the way, an ignored one included.

`push!` pushes only on top of the commit that was checked out, and only while
origin's branch is still there, so it neither brings back a deleted branch nor undoes
a rewind.

Git runs with `release/pinned-object-args` and `release/pinned-object-env`, so no
replace ref or graft in the repository puts another commit in place of the one gh
named.

The review changed these things in what Miniforge wrote:

1. A local branch behind the PR was moved with `git update-ref`. When that branch
   was the one checked out, its files stayed old, and git showed the PR's changes
   as staged reversals, which the next commit would have taken in. Now git moves
   the branch and the files together, and never drops a commit from the branch.
2. A failure said only that the checkout failed. It now prints git's or gh's own
   error.
3. `git push` followed the user's defaults, so with `remote.pushDefault` it went to
   another remote.
4. gh and git could look at different repositories. gh now gets the repository from
   the PR's URL, and origin must be that one.
5. An inherited `GIT_DIR` could point git elsewhere. Commands now start from
   `release/local-git-env`.
6. The fetched refs were read again after the check, so another fetch could swap
   the commit. The checkout now names the commit it checked.
7. With `submodule.recurse`, git entered submodules, whose config nobody checked.
   The fetch, the checkout and the push now stay out of them.
8. The tests build repositories and take a second or more each, so they moved to
   the integration tests.

## Known limits

1. When origin is the operator's fork, the commands refuse the PR, where
   `gh pr checkout` found the right remote.
2. An origin URL with an SSH host alias is refused, since the alias does not show
   which host it stands for.
3. A hook in the operator's global git config still runs. That config is theirs, not
   the PR's, and `release/config-hooks-failure` leaves it alone everywhere.
   So does another program that the operator's config names by a path in the work
   tree, such as a filter, and it runs in the PR's version.
4. `git fetch` and `git push` use the operator's git credentials for origin, where
   `gh pr checkout` could use gh's. When origin's URL holds a password, it is in the
   push command's arguments. Git passes such a URL to its own `https` helper the same
   way on every fetch and push.
5. When a file is in the way of the move, git leaves it alone and the command
   fails, but the PR's branch can by then be the one checked out.
6. When another git command adds a commit to the local branch, or checks it out in
   another work tree, while this one runs, this one fails and says so. The branch
   keeps its commits, but the checkout can be left at the PR's commit with no branch.
7. Since the push goes to origin's URL, settings kept under `remote.origin`, such as
   a proxy for that remote alone, do not apply to it.
8. A checkout whose config includes a file of its own work tree, as some repositories
   ask for, is refused until that include is gone. `gh pr checkout` works there.

## Testing Plan

1. `pr_checkout_integration_test`: 14 tests, 160 assertions, pass under Babashka.
   CI runs them on the JVM.
2. Seventy-seven breakages each fail a test. They include each refusal left out,
   another host accepted, submodules entered, an ignored file overwritten, a branch
   merged, moved over a new commit or moved under another work tree, a push without
   the lease or to the remote's name, replace refs and grafts obeyed, the inherited
   environment, and an error not printed.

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
