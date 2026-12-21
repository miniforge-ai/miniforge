<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): a file written through a committed role link is put back

## Overview

A repository can commit `.miniforge`, or a role file in it, as a symbolic
link to a file of its own. When a session writes its role file through that
link, cleanup now puts the linked file back. API surface class 2: files a
session leaves in the worktree.

## Motivation

Item 2 of #2849. Since #2828, cleanup puts back a role link that the session
replaced. A session that writes *through* the link changes the file behind
it, and cleanup left that change. When the file is in the repository, a fix
could commit an agent's role file over it.

## Layer

Adapter, in the `agent` component.

## Changes in Detail

1. `artifact_session/link_target.clj`, new: what to keep of a role link when
   a session starts. Besides the link, it is the file in the worktree that a
   write would change, with its bytes.
   1. A chain of links is followed to its end, up to 40 of them.
   2. A file that does not exist yet is recorded as absent.
   3. A file outside the worktree is not recorded. Nor is a directory.
2. `artifact_session/readers.clj`:
   1. `role-file-bytes` records links this way.
   2. `restore-role-files!` puts the file behind a link back as it does a
      role file. One that was absent is deleted. If the session has put a
      link on the way to the file, it is left alone and that link is
      returned.

### Decisions

1. A file outside the worktree stays as the session wrote it. Miniforge does
   not write outside the worktree to undo what an agent did there.
2. If a task edits the linked file itself, that edit is undone too. Cleanup
   cannot tell it from a role file written through the link.

## Testing Plan

1. `link_target_test.clj` compares the whole worktree, and a directory
   outside it, before a session and after cleanup:
   1. Writes through a link to a file, to a file that does not exist, to a
      directory, and through two links in a row.
   2. A link that the session wrote through and then replaced.
   3. Links that lead outside the worktree.
   4. A directory on the way to the file, swapped for a link.
   5. Links to a directory, to nothing, to itself and to a device.
2. 12 deliberate changes to the new code, one at a time, were each caught by
   a test. One other was not: a check that keeps a named pipe from being
   read, which git cannot commit.

## Deployment Plan

Merge to main. Nothing to configure.

## Related Issues/PRs

1. #2849: the issue. Its first item, the context cache, has a PR of its own.
2. #2828: role files put back after a session.

## Checklist

- [x] Added tests.
- [x] No default behavior changes for a repository without such a link.
