<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# fix(dag-executor): make a task worktree in a repository with no files

**Branch:** `fix/worktree-in-repo-without-files`
**Base:** `main`

## Overview

A run in a repository whose commit has no files now gets its task worktree. Before,
it stopped there and no phase ran.

## Motivation

A new project can start from an empty commit. A run in one failed with:

```text
Environment acquisition failed: error: pathspec '.' did not match any file(s) known to git
```

After making a worktree, the executor runs `git submodule update ... -- .` (#2677).
Git exits 1 when `.` matches no file.

## Changes in Detail

1. `worktree/submodules.clj`: when that command exits 1, `initialize!` compares the
   id of the commit's tree with the id git gives an empty tree. If they match, there
   are no submodules, and the worktree is ready. Both SHA-1 and SHA-256 repositories
   are covered.
2. Every other failure is refused as before, and the worktree is removed. That
   includes a timeout and an interrupt in a repository with no files.
3. When the submodule command succeeds, the git commands are the same as before.

The `.` stays. Without it, git leaves out submodules that a `submodule.active`
setting does not name. A clone with two submodules and that setting got only one.

## Known limits

1. A repository with no commits still fails, as there is no commit to branch from.
   The open PR #3393 changes that error.
2. Only local runs were tried. A governed run also makes a task worktree, but was
   not run in a repository with no files.

## Testing Plan

1. `worktree-test` has mocked cases for a commit with no files, one with files, an
   unnamed tree, a timeout and an interrupt.
2. `worktree-without-files-integration-test` makes a worktree with real git, in a
   SHA-1 and a SHA-256 repository. It fails without the fix.
3. Seven wrong versions of the change each fail at least one of these tests.
4. A workflow was run in a repository with no files, with stub phases. It failed
   before the change. It now completes, and the files its phases write are committed
   to the task branch and saved in the bundle.

## Deployment Plan

None.

## Related Issues/PRs

1. #2677 added the submodule step.
2. #3352 and #3407 are open and change `initialize!` too. Whichever merges later has
   a small conflict there.
