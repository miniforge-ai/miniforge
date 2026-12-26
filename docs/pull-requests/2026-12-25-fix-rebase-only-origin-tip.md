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
   1. It asks origin for the branch's tip. The worktree must have that branch checked out
      at that commit. If not, the result is the error `:branch-not-at-origin`.
   2. It replays the tip by its id, with HEAD detached, so no local branch moves.
   3. It pushes the result by its id through `release/push-commit!`, which the fix loop
      uses too. Origin takes it only while its branch is still at that tip.
   4. The local branch moves after the push succeeds. The worktree ends on the branch
      again, whether or not the rebase worked.
   5. Git runs as it does for the fix loop: no hook from the hooks directory, no replace
      refs, and a deadline.
2. `merge/fetch-pr-branch` reads the PR's base branch too, and the rebase uses it.
3. `rebase-pr!` in the interface takes the base branch as its third argument. Nothing
   outside pr-lifecycle calls it.

## Testing Plan

1. `branch_rebase_integration_test.clj`, new, in `projects/miniforge/test`: 7 tests on
   real repositories.
   1. A stale branch is replayed on a base that is not `main`, and pushed. A second call
      changes nothing.
   2. An unpushed commit, another branch, a detached HEAD and a branch behind origin's are
      each refused. The worktree and origin stay as they were.
   3. A local branch named like the tip's id, and a replace ref for the tip, do not get an
      unread commit pushed.
   4. After a conflict, no rebase is under way. After a refused push, the same call can
      succeed.
   5. No hook of the checkout runs, and no other local branch moves.
2. `merge_test.clj`: the base is read from GitHub's answer, and the merge path passes it on.
3. Seven changes to the code each made a test fail: no check of the worktree, bare commit
   ids, hooks left on, no abort, no return to the branch, the local branch not moved, and
   `rebase.updateRefs` left on.

## Deployment Plan

Merge to main. No configuration changes.

## Known Limits

1. This path runs only in the PR controller's merge step, which no shipped workflow
   reaches yet (#2750). The improvement catalog merges with automatic rebase off.
2. A hook that the git config itself defines (git 2.54 and later) can still run during the
   rebase. The push is refused while the repository's own config has one.
3. The other pushes that #2944 lists are not changed here.

## Related Issues/PRs

1. #3051: the issue this closes.
2. #2944: other pushes to PR branches that skip the fix loop's checks.
3. #2830, #3286: the fix loop's own checks.

## Checklist

- [x] Added tests.
- [x] Updated the interface's docstring.
