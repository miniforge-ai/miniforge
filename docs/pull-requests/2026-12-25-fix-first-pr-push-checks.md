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

No shipped workflow calls `create-pr!` yet. The PR lifecycle needs it to work.

## Changes in Detail

1. `first_push.clj` is new. `commit-and-push!` writes the files, commits them and pushes.
   1. It refuses at the start while the checkout's git config defines a hook. Such a hook
      runs even with the hooks directory off, and the commit runs git before the push.
   2. HEAD must be a commit that the base branch holds on origin. Otherwise the PR would
      carry commits no gate read. The error, `:unpublished-commits`, names them. Origin
      itself is asked for the base's tip, which is then fetched (`origin_tip.clj`, new).
   3. The push goes through `checked-push/push!`: the `:syntax` and `:no-secrets` gates
      read the commit, and hooks are off.
   4. Origin must not have the branch yet. The push's lease expects the all-zero id,
      which git takes to mean that.
   5. A commit that is refused stays in the worktree.
   6. A step that throws, as when git cannot start, gives the error `:git-failed`. The
      controller then fails as it does for any other error.
2. `fix_commit.clj` is new and holds the body of `fix-loop/commit-fix`. Both paths use it.
   It refuses to commit while the index holds someone else's staged changes. It also
   refuses when the config defines a hook by then: the agent's files can include one that
   the config reads.
3. `controller.clj`: `commit-and-push!` and `open-pr!` replace `apply-code-to-files!`,
   `commit-changes!` and `push-and-create-pr!`. The PR's head is the branch that was
   pushed, by name, whatever is checked out by then (`:head-branch`, from #3449).
4. `fix-loop/apply-fix-to-worktree` creates a new file's folder. The CI and review fixes
   write their files with it too. When a fix that put a folder where a file was is taken
   back, the empty folders go and the file returns.
5. Two messages that named the fix loop now fit both paths: the refusal over staged
   changes, and the reflog entry.

## Testing Plan

1. `first_push_integration_test.clj`, new, in `projects/miniforge/test`: 10 tests on real
   repositories.
   1. Origin's new branch is one commit on the base, with the agent's two files changed. A
      file the agent did not write stays out.
   2. A credential, a commit origin lacks, another writer's staged file, and a branch
      origin already has each stop the PR. GitHub is not asked to open it.
   3. A commit that origin has on another branch stops the PR too, also when a local ref
      says that the base branch has it. A base that moves on meanwhile does not stop it.
   4. No commit or push hook runs. One that the git config defines stops the PR before any
      file is written, and one that the agent's files add stops it before the commit.
   5. A worktree that is deleted before the base is fetched gives an error, and nothing is
      thrown.
2. `controller_test.clj`: tests for the two new steps replace those for the three old ones.
   `fix_loop_head_test.clj`: a write into a missing folder no longer fails, so the test of a
   failed write now writes to a path that is a folder.
   `fix_loop_test.clj`: a file that a fix replaced with a folder is put back. What another
   process put in that folder stays, and no link is followed.
3. Thirteen changes to the code each made a new test fail: no check of HEAD, a lease on
   whatever origin has, no gates, a refusal the controller ignores, a file left out of the
   commit, no check of the config for hooks, before the files are written or after, three
   wrong readings of the base's tip, two ways to delete too much when a fix is taken back,
   and no catch for a git that cannot start.

## Deployment Plan

Merge to main. No configuration changes.

## Known Limits

1. A second `create-pr!` in a worktree whose first push failed is refused, because HEAD
   then holds a commit origin lacks. The error names the commit.
2. A fix that is refused leaves the other folders it made, empty. Git does not list them.
3. `release/create-branch!` still runs git with the checkout's hooks on. It runs before
   the agent's files are written.
4. Whether the base holds HEAD is read from the checkout's own objects. They are not each
   checked against their ids, as those of the pushed commit are.
5. `branch_rebase.clj` in #3422 has its own copy of what `origin_tip.clj` does. Both PRs are
   at the size limit, so a small PR drops the copy once both have merged.

## Related Issues/PRs

1. #2944: the issue this is part of. The pushes of `mf pr respond` and of the policy
   responder are not changed here.

## Checklist

- [x] Added tests.
- [x] Updated docstrings.
