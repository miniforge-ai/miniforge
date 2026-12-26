<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: merging parent branches runs no git hook

## Overview

A task that depends on several tasks starts from a merge of their branches. The git
commands of that merge, and of the commit that resolves a conflict in it, now run with
the hooks directory off.

## Motivation

Found while working on #2944. The merge works on branches that no one has reviewed yet,
so the repository's hooks should not be part of it. The commits already passed
`--no-verify`, but that skips only some hooks. `post-checkout`, `post-merge`,
`prepare-commit-msg` and `reference-transaction` still ran.

## Changes in Detail

1. `dag-merge-git/run-git` puts `pr-lifecycle/hooks-disabled-git-args` before each
   command. These are the options the fix loop and the release phase already use.
2. `merge_resolution.clj` had its own copy of `run-git`. The copy is removed, and the
   resolution's commands go through the shared one.

## Testing Plan

1. `dag_merge_hooks_integration_test.clj`, new, in `projects/miniforge/test`. Its
   repository tracks its hooks, and `core.hooksPath` points at them.
   1. Plain git runs a hook in that repository, even with `--no-verify`.
   2. A clean merge and a merge with a resolved conflict both succeed, and no hook runs.
2. The second test fails when the shared runner loses the options, and when only the
   resolution's commit does.
3. The existing merge and resolution tests pass unchanged.

## Deployment Plan

Merge to main. No configuration changes. A repository whose own hooks were meant to run
during these merges no longer gets them. The branches' own commits are not affected.

## Known Limits

1. A hook that git config defines by name (`hook.<name>.command`, git 2.54 and later)
   still runs. No git option turns all of those off.
2. Filters and merge drivers that git config names still run.

## Related Issues/PRs

1. #2944: runs the PR lifecycle's pushes with hooks off.

## Checklist

- [x] Added tests.
- [x] Updated docstrings.
