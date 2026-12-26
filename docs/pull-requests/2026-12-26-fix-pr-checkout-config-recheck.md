<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(cli): pr-checkout checks git's config again after each checkout

**Branch:** `fix/pr-checkout-config-recheck`
**Base:** `mf/create-aiminiforgeclimaincommandspr-chec-bd26ad8c` ([#3458](https://github.com/miniforge-ai/miniforge/pull/3458))

## Overview

`checkout-pr!` checks that git's config is safe before it runs git. It now checks
again after each checkout, and refuses a local branch that only points to another
one.

## Motivation

Copilot's review of [#3458](https://github.com/miniforge-ai/miniforge/pull/3458)
found four cases the first check cannot see. Each was reproduced with Git 2.48.1.
That PR is at the size limit, and nothing calls the namespace before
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

## Changes in Detail

1. **`check-out!`** checks the config after git's checkout, and fails when that
   check fails. All three checkouts go through it, so cases 1 to 3 stop before the
   next git command that could act on the config.
2. **`movable?`** refuses a symbolic ref, also one whose target does not exist. It
   now answers for a missing branch too, which `checkout-pr!` asked separately.
3. **`safe-config?`** looks at a config file's path as written and as resolved. A
   path that goes directly through the work tree is refused before anything is
   checked out. It leaves out `.git`, where a commit can have no file, so a
   `.git` that is a link to a directory elsewhere still works.
4. **Two messages** said that git was not run. The check now also runs after a
   checkout, so they say "Stopped".

## Known limits

When the check after a checkout refuses, the work tree stays at the PR's commit.
Going back would need git to run with the config that was refused. That config
also applies to the operator's next git command there.

## Testing Plan

1. `pr_checkout_integration_test.clj` covers the four cases, and a `.git` that is a
   link. The new cases fail with #3458's code.
2. All 15 tests of the file pass under Babashka with Git 2.48.1.
3. 14 changes that each break one part of this fix were tried. The tests caught
   every one.

## Deployment Plan

Merge after #3458 and before #3465.

## Related Issues/PRs

- [#3458](https://github.com/miniforge-ai/miniforge/pull/3458) adds the namespace.
- [#3465](https://github.com/miniforge-ai/miniforge/pull/3465) is its first caller.

## Checklist

- [x] Each finding has a test that fails without the fix
- [x] User-facing text is in the message catalog
- [x] clj-kondo and stratum lint pass
