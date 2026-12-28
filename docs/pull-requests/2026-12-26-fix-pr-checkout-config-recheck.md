<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(cli): pr-checkout checks git's config again after each checkout

**Branch:** `fix/pr-checkout-config-recheck`
**Base:** `main`

## Overview

`checkout-pr!` checks that git's config is safe before it runs git. It now checks
again after each checkout, and refuses a local branch that only points to another
one.

## Motivation

Copilot's review of [#3458](https://github.com/miniforge-ai/miniforge/pull/3458)
found four cases the first check cannot see. Each was reproduced with Git 2.48.1.
That PR was at the size limit, and nothing calls the namespace before
[#3465](https://github.com/miniforge-ai/miniforge/pull/3465), so the fix is here.

1. A config path can lead through a link in the work tree to a file elsewhere. The
   PR can point the link at a file of its own.
2. `.git/config.worktree` can be a link to an empty file of the work tree.
   `git config --list --show-origin` names no file without entries, and the PR can
   fill it.
3. `includeIf.onbranch` can add a hook for the PR's branch. For a branch that is
   not in the clone yet, the first check ran while another branch was checked out.
4. The local branch can be a symbolic ref. The fetch that moves it then moves the
   branch it points to, even when another work tree has that one checked out.

The review of this PR found three more, reproduced the same way.

1. The file of case 2 can set `core.worktree`. Git then reports another directory as
   the work tree, and the check took that for the place a PR can write to.
2. A path can enter the work tree through a link elsewhere and leave it again
   through a link in it. Neither its first form nor its last is in the work tree.
3. The directory given can itself be a path through a link that the repository
   holds. The PR can point that link at another work tree. The second check then
   looked at that one, and the PR's branch was checked out there.

## Changes in Detail

1. **`check-out!`** checks two things after git's checkout, and fails when either
   check fails: that the directory still leads to the same place, and the config.
   All three checkouts go through it, so cases 1 to 3, and a link that moved, stop
   before the next git command.
2. **`movable?`** refuses a symbolic ref, also one whose target does not exist. It
   now answers for a missing branch too, which `checkout-pr!` asked separately.
3. **`safe-config?`** follows a config file's path one name at a time, links and `..`
   included, as the system does. It refuses the path as soon as it goes through the
   work tree. It follows 40 links, as many as Linux does. It leaves out `.git`, where
   a commit can have no file, so a `.git` that is a link to a directory elsewhere
   still works.
4. **It also refuses a moved work tree**: the directory that git reports has to be the
   closest one with a `.git`. That does not depend on the config.
5. **Two messages** said that git was not run. The check now also runs after a
   checkout, so they say "Stopped".

## Known limits

A repository whose own config sets `core.worktree` to another directory is refused.

So is a PR that points the link at another directory of the same work tree.

When the check after a checkout refuses, the work tree stays at the PR's commit.
Going back would need git to run with the config that was refused. That config
also applies to the operator's next git command there.

## Testing Plan

1. `pr_checkout_integration_test.clj` covers the seven cases, and what is allowed:
   a `.git` that is a link, an include that leads back into `.git`, another work
   tree of the same clone, and a link that the PR leaves alone. The tests fail with
   #3458's code. Those for the three cases found here also failed with the code
   that was reviewed, and so did the one with a path of exactly 40 links.
2. All 16 tests of the file pass under Babashka with Git 2.48.1.
3. 33 changes that each break one part of this fix were tried. The tests caught
   every one.

## Deployment Plan

Merge before #3465, the first caller.

## Related Issues/PRs

- [#3458](https://github.com/miniforge-ai/miniforge/pull/3458) adds the namespace.
- [#3465](https://github.com/miniforge-ai/miniforge/pull/3465) is its first caller.

## Checklist

- [x] Each finding has a test that fails without the fix
- [x] User-facing text is in the message catalog
- [x] clj-kondo and stratum lint pass
