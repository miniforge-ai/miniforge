<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: a stale PR's rebase pushes only what origin already has

## Overview

When an approved PR is behind its base, the merge path rebases its branch and
force-pushes it. It now replays the commits origin has, and nothing else. A worktree that
holds other commits is refused, and they stay where they are.

## Motivation

Closes #3051. The old rebase replayed whatever the worktree had checked out, then pushed
the local branch. No gate reads that push. A commit the fix loop had refused could stay
on the local branch, and a later rebase would then push it.

Three more faults were in the same function:

1. It always rebased onto `main`, whatever the PR's base was.
2. A rebase that met a conflict was left under way in the worktree.
3. A push that failed left the local branch rebased, and origin's not.

## Changes in Detail

1. `branch_rebase.clj` is new and holds `rebase-pr!`, moved out of `merge.clj`.
   1. It refuses at the start while the checkout's git config defines a hook (git 2.54 and
      later). The push refuses one too, but the rebase runs git before it. The config is
      read again right before each later command in the checkout that can run a hook.
   2. It asks origin for the tips of the branch and of its base. The worktree must have
      the branch checked out at origin's tip. If not, the result is the error
      `:branch-not-at-origin`. Fetching the base moves no ref, whatever branch the
      config maps it to.
   3. It replays the tip on the base, both by id, in a repository of its own (item 2).
   4. It checks that the worktree's files can move to the result. A local change or an
      untracked file in the way is an error before anything is pushed.
   5. It pushes the result by its id through `release/push-commit!`, which the fix loop
      uses too. Origin takes it only while its branch is still at that tip. A push that
      was stopped before origin answered is a `:push-failed` with the commit, and
      `:outcome-unknown?` true.
   6. The worktree's branch moves after the push succeeds. If a process made it a symbolic
      ref meanwhile, the branch that ref names does not move. The files move too, if the
      worktree still has the branch checked out. If either cannot, or git cannot start,
      the result is the error `:worktree-behind`, with the commit origin has.
2. `branch_rebase/replay.clj` is new. It makes a temporary repository that reads the
   checkout's objects, and rebases there.
   1. It takes only the committer and the signing settings from the checkout's config. If
      git cannot list them, the replay stops, so a checkout that asks for signed commits
      never gets an unsigned one. No merge driver, filter or hook that the checkout names
      runs in the replay.
   2. Nothing in the checkout moves, so an interrupt leaves no rebase under way there.
3. `merge/fetch-pr-branch` reads the PR's base branch too, and the rebase uses it.
4. `rebase-pr!` in the interface takes the base branch as its third argument. Nothing
   outside pr-lifecycle calls it.

## Testing Plan

1. `branch_rebase_integration_test.clj`, new, in `projects/miniforge/test`: 20 tests on
   real repositories.
   1. A stale branch is replayed on a base that is not `main`, and pushed. A second call
      changes nothing.
   2. An unpushed commit, another branch, a detached HEAD and a branch behind origin's are
      each refused. The worktree and origin stay as they were.
   3. A local branch named like the tip's id, and a replace ref for the tip, do not get an
      unread commit pushed.
   4. After a conflict, no rebase is under way. After a refused push, the same call can
      succeed. After a push with no answer, the error names the commit.
   5. No hook or merge driver of the checkout runs, and no other local branch moves. A
      hook that its git config defines is refused before it can run, also one that is added
      during the replay or after the push.
   6. A commit made in the worktree during the replay is not pushed, and neither is one
      written to FETCH_HEAD.
   7. After an interrupt, the worktree is as it was and the temporary repository is gone.
   8. A branch that cannot move after the push is reported, and so is a deleted worktree.
      One that switched to another branch or a detached HEAD meanwhile keeps its files.
      Uncommitted work is kept.
   9. A shallow checkout can be rebased, and a repository with SHA-256 ids can be replayed.
   10. The checkout's committer and signing settings hold in the replay, an empty one too.
       When signing fails, or git cannot list the settings, nothing is pushed.
2. `merge_test.clj`: the base is read from GitHub's answer, and the merge path passes it on.
3. Twenty-three changes to the code each made a test fail: the base read from FETCH_HEAD, no
   check of the config for hooks, no check that the files fit, no index refresh, a failed
   branch move ignored, the branch moved from any commit, the files not moved, no shallow
   file, the default object format, no committer, the temporary repository left behind, the
   files moved whatever is checked out, an exception after the push passed on, a stopped
   push without its commit, `:outcome-unknown?` always false or always true, a symbolic
   ref followed, settings that git could not list ignored, no signing setting, an empty
   setting taken as true, no `committer.name`, a check for hooks left out before the fetch
   or later, and a fetch that moves the refs the config maps.
4. The suite passes with a global git config that has no identity and a signing program
   that fails.

## Deployment Plan

Merge to main. No configuration changes.

## Known Limits

1. This path runs only in the PR controller's merge step, which no shipped workflow
   reaches yet (#2750). The improvement catalog merges with automatic rebase off.
2. The replay reads objects from the checkout's own store. It does not check each one
   against its id, as the fix loop's push does.
3. The worktree is checked for its branch, and its config for hooks, right before each
   command that depends on it. A process that changes one in the moment between can still
   get the rebased files, or have its hook run.
4. A signing program that the checkout's config names is not used, and a relative path to
   an SSH key is not found. If signing then fails, the rebase stops with nothing pushed.
   The next PR for this path fixes both. This one is at the size limit.
5. The push moves the ref that the config maps the PR's branch to, as any push does. That
   is `refs/remotes/origin/<branch>` unless the config says otherwise. Every push through
   `release/push-commit!` does the same.
6. The other pushes that #2944 lists are not changed here.

## Related Issues/PRs

1. #3051: the issue this closes.
2. #2944: other pushes to PR branches that skip the fix loop's checks.
3. #2830, #3286: the fix loop's own checks.

## Checklist

- [x] Added tests.
- [x] Updated the interface's docstring.
