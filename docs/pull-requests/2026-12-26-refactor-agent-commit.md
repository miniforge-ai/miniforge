<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: a fix can write a file in a new folder

## Overview

A CI or review fix that adds a file in a folder the checkout lacks is now written. The code
that commits an agent's files moves out of the fix loop, so that a PR's first commit can use
it too.

## Motivation

Part of #2944. `fix-loop/apply-fix-to-worktree` wrote a new file without making its folder,
so such a fix failed. #3437 needs both the write and the commit for the push that opens a
PR. These parts stand alone, and #3437 is at the size limit, so they come first.

## Layer

Application: the `pr-lifecycle` component.

## Changes in Detail

1. `fix-loop/apply-fix-to-worktree` makes the folder of each file it writes.
2. `fix-loop/take-back-fix!`: a refused fix may have put a folder where a file was. The
   empty folders there are deleted, and the file returns. A folder that holds something
   else stays, and no link is followed.
3. `fix_commit.clj` is new and holds the body of `fix-loop/commit-fix`, which now calls it.
4. That commit reads the config for hooks first, and stages nothing when it defines one. The
   push made this check already, after the commit.

## Testing Plan

1. `fix_loop_test.clj`: a file that a fix replaced with a folder is put back. What another
   process put in that folder stays.
2. `fix_loop_head_test.clj`: a write into a missing folder no longer fails, so the test of a
   failed write now writes to a path that is a folder.
3. `fix_git_integration_test.clj`: a fix to a file that the config includes, which then
   defines a hook, is not committed, and the hook does not run.
4. The existing tests of `commit-fix` cover the moved code. They did not change.

## Deployment Plan

Merge to main. No configuration changes.

## Known Limits

1. A fix that is refused leaves the other folders it made, empty. Git does not list them.

## Related Issues/PRs

1. #2944: the issue this is part of.
2. #3437: the first push of a PR, which uses `fix_commit.clj`.

## Checklist

- [x] Added tests.
- [x] Updated docstrings.
