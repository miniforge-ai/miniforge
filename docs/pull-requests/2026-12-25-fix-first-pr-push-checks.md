<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: the push that opens a PR is checked first

## Overview

The PR lifecycle controller now commits exactly the files the agent wrote, runs the fix
gates on that commit, and pushes it by its id. Before, it pushed the branch with no
check, and the commit did not hold the agent's files.

## Motivation

Part of #2944. A run of `create-pr!` on a real repository showed three faults:

1. The agent's files were written but never staged. With nothing staged, the commit failed.
2. With a file staged by someone else, the commit held that file and not the agent's.
3. A new file in a new folder could not be written, because nothing created the folder.
   A smaller PR, split out of this one, fixes that part.

No shipped workflow calls `create-pr!` yet. The PR lifecycle needs it to work.

## Changes in Detail

1. `first_push.clj` is new. `commit-and-push!` writes the files, commits them and pushes.
   1. It refuses while the repository's own config defines a hook or picks a program, as a
      rebase does (`branch_rebase/origin_config.clj`, #3468). It looks at the start, and
      again once the files are written: the agent's files can include one that the config
      reads, and the commit runs git before the push.
   2. The PR's branch must be checked out, at a commit that the base branch holds on
      origin. Otherwise the PR would carry commits no gate read. The error,
      `:unpublished-commits`, names them. Origin itself is asked for the base's tip, which
      is then fetched (`origin_tip.clj`, new). The fetch reads no bundle that the config
      names, and moves no ref.
   3. The push goes through `checked-push/push!`: the `:syntax` and `:no-secrets` gates
      read the commit, and hooks are off.
   4. The commit is pushed only while origin is pushed to the addresses it was when the
      base was read. An agent's file can be one that the git config includes, and so
      change them. Git is asked for them by origin's name, since origin can have a file of
      its own under `.git/remotes`.
   5. Origin must not have the branch yet. The push's lease expects the all-zero id,
      which git takes to mean that.
   6. A commit that is refused stays in the worktree.
   7. A step that throws, as when git cannot start, gives the error `:git-failed`. The
      controller then fails as it does for any other error.
2. `fix-commit/commit!`, which that smaller PR took out of the fix loop, commits for both.
   1. It now takes the branch to move. That branch gets the commit even if another process
      checks out a different one meanwhile. The fix loop still moves HEAD.
   2. It refuses when the config defines a hook by then: the agent's files can include one
      that the config reads.
3. `controller.clj`: `commit-and-push!` and `open-pr!` replace `apply-code-to-files!`,
   `commit-changes!` and `push-and-create-pr!`. The PR's head is the branch that was
   pushed, by name, whatever is checked out by then (`:head-branch`, from #3449).
4. Two messages that named the fix loop now fit both paths: the refusal over staged
   changes, and the reflog entry. So do two that named a rebase.

## Testing Plan

1. `first_push_integration_test.clj`, new, in `projects/miniforge/test`: 12 tests on real
   repositories.
   1. Origin's new branch is one commit on the base, with the agent's two files changed. A
      file the agent did not write stays out.
   2. A credential, a commit origin lacks, another writer's staged file, and a branch
      origin already has each stop the PR. GitHub is not asked to open it.
   3. A commit that origin has on another branch stops the PR too, also when a local ref
      says that the base branch has it. A base that moves on meanwhile does not stop it.
   4. No commit or push hook runs. A hook or a filter that the git config names stops the
      PR before any file is written. One that the agent's files add stops it before they
      are staged. Neither runs.
   5. A worktree that is deleted before the base is fetched gives an error, and nothing is
      thrown.
   6. A process checks out another branch, before the files are written or after, or makes
      the PR's branch a symbolic ref to it. The other branch does not move.
   7. An agent's file that changes where origin is pushed to stops the PR, in three forms.
      Neither repository gets the branch.
2. `controller_test.clj`: tests for the two new steps replace those for the three old ones.
3. Seventeen changes to the code each made a new test fail: no check of HEAD, a lease on
   whatever origin has, no gates, a refusal the controller ignores, a file left out of the
   commit, no check of the config, before the files are written or after, three
   wrong readings of the base's tip, no catch for a git that cannot start, no check of the
   branch, two ways to move the wrong one, and three to miss a changed
   address.

## Deployment Plan

Merge to main. A repository whose own config names a program for git, such as a filter or
`core.sshCommand`, must move that setting to the global config before `create-pr!` runs
there. The refusal says so.

## Known Limits

1. A second `create-pr!` in a worktree whose first push failed is refused, because HEAD
   then holds a commit origin lacks. The error names the commit.
2. When another process checks out a different branch while the files are written, the
   index there holds the agent's files as staged changes.
3. `release/create-branch!` still runs git with the checkout's hooks on. It runs before
   the agent's files are written.
4. Whether the base holds HEAD is read from the checkout's own objects. They are not each
   checked against their ids, as those of the pushed commit are.
5. `branch_rebase.clj` has its own copy of what `origin_tip.clj` does. A PR drops the
   copy once this has merged. It also gives the config's refusal an error code of its own,
   which is `:rebase-failed` here, and checks where the push goes as the rebase does.

## Related Issues/PRs

1. #2944: the issue this is part of. The pushes of `mf pr respond` and of the policy
   responder are not changed here.
2. `2026-12-26-refactor-agent-commit.md`: the PR split out of this one, which merged first.
3. #3468: the config check, from the rebase.

## Checklist

- [x] Added tests.
- [x] Updated docstrings.
