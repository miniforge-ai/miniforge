<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: a rebase takes the programs git runs from the operator's config

## Overview

The rebase of a stale pull request runs git in the checkout. The programs that git
starts for it now come only from the operator's config, which is git's global or system
config.

## Motivation

A rebase signs with the program and the key that the checkout's config names (#3454).
The key can stay there. Which program runs is the operator's choice, so it belongs in
the operator's config.

## Layer

Application: the `pr-lifecycle` component.

## Changes in Detail

1. `branch_rebase/checkout_config.clj` is new. It lists the checkout's settings with the
   scope of each. The rebase is refused when the repository's own config sets one that
   names a program. That is the local and worktree scopes, with the files they include.
2. The programs are those that a rebase's git commands could run: to reach origin, to
   ask for a credential, to list or keep objects, to filter a file, or to sign. The
   settings that Git LFS reads for its extensions and transfer programs count too.
3. The check comes right before each git command that runs in the checkout, with the
   check for hooks that was there. `branch_rebase.clj` and `replay.clj` call both as
   one.
4. The code that passes the signing settings to the replay moves to the new file. It
   reads them from the listing that was checked. Only a key's path is still looked up in
   the checkout.
5. The files of the worktree move with `--no-recurse-submodules`. A submodule has a
   config of its own.

### Decisions

1. **The rebase is refused, not run without the setting.** Without its filter, a file
   would be written with the wrong text. Without its signing program, a commit might not
   be signed.
2. **Any such setting is refused, whatever its value.** That includes a
   `core.sshCommand` or a Git LFS filter that someone set for one repository. The
   message names the settings. It says to use `includeIf` in the global config, which
   can still limit one to a repository.
3. **A blank value is accepted.** It names no program. An empty `credential.helper` is
   the usual way to clear the list.

### Known Limits

1. With `submodule.recurse` on, a rebase used to move the submodules' files too. They
   now stay at their commit until `git submodule update`, as they do without that
   setting.

## Testing Plan

`branch_rebase_integration_test.clj`, on real repositories:

1. Each of 21 settings in the repository's own config stops the rebase before anything
   moves, and its program does not run. So does one in the worktree's config or an
   included file.
2. A filter named while origin is asked, during the replay, before the push or after it
   does not run.
3. The global config's signing program signs with the checkout's key, in three forms.
4. A submodule's own filter does not run.
5. Weakened versions of the check each failed a test.

## Deployment Plan

Merge to main. A repository whose own config names such a program must move that setting
to the global config before its pull requests are rebased again. Until then the rebase
is refused with the message above.

## Related Issues/PRs

1. #3422: the rebase.
2. #3454: signing in the rebase.

## Checklist

- [x] Added or updated tests.
- [x] The refusal has its own message.
