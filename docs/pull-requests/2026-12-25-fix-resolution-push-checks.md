<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: a conflict resolution is checked before it is pushed

## Overview

When a PR conflicts with its base, an agent can resolve the conflict and miniforge
pushes the result to the PR branch. That push now gets the fix loop's checks: the
gates read the commit first, and it is pushed by its id with hooks off.

## Motivation

Part of #2944. The old push ran `git push origin HEAD:<branch>`. No gate read what the
agent wrote, the checkout's hooks ran, and any other commit on HEAD went along.

## Changes in Detail

1. `checked_push.clj` is new. Its `push!` sends a commit that holds an agent's work.
   1. The commit must have exactly the parents the caller names, in that order. Anything
      else is refused as `:unexpected-parents`.
   2. The `:syntax` and `:no-secrets` gates read the commit's files, measured from the
      parent the caller names as the base.
   3. Origin takes the push only while the branch is at the commit the caller expects.
   4. A refused or failed commit stays in the worktree. The error names it.
   5. It refuses at the start while the checkout's git config defines a hook (git 2.54
      and later). The gates run git too, and the push's own check comes after them.
2. `conflict_resolution/push.clj` is new and holds `push-resolution!`, moved out of
   `conflict_resolution/git.clj`. It pushes the commit the resolver returned, not HEAD.
   1. That commit must be the merge of the PR's base commit into the PR's head commit.
   2. The gates measure from the base commit. They read all of the PR's changes and
      nothing the merge brought in, so a credential-shaped line that the base branch
      already holds does not stop a resolution.
3. `store_push.clj` is new and holds the body of the fix loop's push, moved out of
   `fix_loop.clj`. Both pushes use it. It copies checked objects into a store made for the
   push, and git reads only that store.
4. `fix-head/write-store!` takes the list of commits to mark as shallow. A fix has one
   parent, and a resolution has two.
5. The checked push sets `push.negotiate`. The base branch may move on while the agent
   works. Git then has to ask origin whether it has the commit that was merged.
6. `conflict-resolution.git/rev-parse` is removed. Only the old push used it.
7. `release-executor` exports `config-hooks-failure`, the check its push already makes.
   `fix-stage/check-hooks` calls it for code that runs git before the push.
8. `fix-loop/check-fix` redacts the message of a failed gate before it logs or returns
   it. The syntax gate's message holds text from the file. The fix loop gets this too.

## Testing Plan

1. `conflict_resolution_push_integration_test.clj`, new, in `projects/miniforge/test`:
   7 tests on real repositories.
   1. A resolution is pushed, both when the base is where it was and when it moved on.
   2. A resolution is pushed when the base already holds a credential-shaped line.
   3. A resolution that adds a credential is refused, and the error does not repeat it.
      The same holds for one inside a literal that cannot be read.
   4. An extra commit, a merge of another commit, and no commit are each refused.
   5. A PR branch that moved on origin is not overwritten.
   6. No hook of the checkout runs. One that its git config defines is refused before the
      gates run.
2. `conflict_resolution_test.clj`: the resolver's commit is the one handed to the push,
   though HEAD has a later one.
3. The fix loop's own push tests pass unchanged, apart from the one call to
   `write-store!`.
4. Eleven changes to the code each made a new test fail: no negotiation, no parent check,
   no gates, hooks left on, the head commit left out of the store, one parent marked
   shallow, a lease on whatever origin has, the checkout measured from the base, the
   base's texts not given to the gates, no check of the config before them, and the
   gates' message not redacted.

## Deployment Plan

Merge to main. No configuration changes.

## Known Limits

1. Nothing in pr-lifecycle starts the merge that the resolver works on. Until something
   does, this path ends with `:no-conflicts-detected` and pushes nothing.
2. A PR whose own changes fail a gate gets no resolution pushed, even when the
   resolution is clean.
3. The commit itself is made by `workflow/merge-resolution`. It turns the hooks directory
   off since #3418, but not a hook that git config defines.

## Related Issues/PRs

1. #2944: the issue this is part of. The other pushes it lists are not changed here.
2. #2830, #3286: the fix loop's checks and its push by id.

## Checklist

- [x] Added tests.
- [x] Updated docstrings.
