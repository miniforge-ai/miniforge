<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: a PR can be opened from a branch given by name

## Overview

`release/create-pr!` takes a new option, `:head-branch`. The PR is opened from that branch,
whatever is checked out. If the branch already has an open PR into the same base, that PR is
reused.

## Motivation

`create-pr!` uses the branch that is checked out. When another process switches the checkout
between a push and this call, the PR opens from the wrong branch. #3437 pushes a branch and
then opens its PR, and needs to name it. That PR is at the size limit, so this part comes
first, on its own.

## Layer

Infrastructure: the `release-executor` component.

## Changes in Detail

1. `git.clj`: `create-pr!` passes the named branch to `gh pr create --head`, with origin's
   owner in front, as it does for the branch checked out. A blank or unsafe name is
   refused before `gh` runs.
2. `pr_lookup.clj`: `open-argv` lists the open PRs from a branch of that name into the
   requested base. `gh` matches the name in every fork, so `open-url` picks the PR from
   the head's own owner. When the head names no owner, it picks the one from the base
   repository. The listing has no limit that could leave that PR out.
3. When none matches, the error says so. It names `gh pr list`, the head and the base, and
   does not show another fork's PR.
4. Callers that give no `:head-branch` see no change. They still reuse a PR through
   `gh pr view`.

## Testing Plan

1. `pr_lookup_test.clj`: a PR from the head's owner is picked among PRs of other forks, one
   of them deleted. Logins are compared without regard to case, as GitHub does.
2. `git_test.clj`: with another branch checked out, the PR of the named branch and base is
   reused. When only a fork has one, the call fails. A blank name fails too, and `gh` does
   not run.
3. Ten weakened versions of the code each failed a test.
4. By hand: the listing command, run by the real `gh` on a branch of this repository, gave
   its PR in the form that the tests use. On a public repository where 226 PRs share a
   branch name, a limit of 100 listed 100 of them. The limit used here listed all 226.

## Deployment Plan

Merge to main, before #3437. No configuration changes.

## Known Limits

The sandbox backend's `create-pr!` has no such option. Nothing calls it with a branch other
than the one checked out.

## Related Issues/PRs

1. #3437: the first caller that names its branch.
2. #2944: the issue that #3437 is part of.

## Checklist

- [x] Added tests.
- [x] Updated docstrings.
