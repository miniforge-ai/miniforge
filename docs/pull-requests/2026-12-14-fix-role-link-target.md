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
   2. A file that does not exist yet is recorded as absent. So is one in
      directories not made yet, unless a name below them is `.` or `..`.
   3. A file outside the worktree is not recorded. Nor is a directory or a
      root.
   4. Nor is a file in a directory that cannot be searched. Whether it is
      there cannot be told, and cleanup deletes a file recorded as absent.
2. `artifact_session/link_path.clj`, new: follows the links on a path and
   finds where a write to its end lands. A directory on the way that is a
   link counts as where it leads, made or not, up to 40 such links. It is
   apart from `link_target.clj` so that each file has at most three layers.
   The walk starts from the path made absolute, without normalizing it, so
   a relative workdir that is a link has a directory to read it from.
3. `artifact_session/readers.clj`:
   1. `role-file-bytes` records links this way.
   2. `restore-role-files!` puts the file behind a link back as it does a
      role file. One that was absent is deleted. If the session has put a
      link on the way to the file, it is left alone and that link is
      returned.
4. `artifact_session.clj`: `cleanup-session!` puts the role files back
   after it cleans up the config files, not before. A role link can lead to
   a config the session wrote, such as `.cursor/mcp.json`. Put back first,
   that config no longer held the session's bytes, and the Cursor cleanup
   deleted a config that named no server. The role files are put back in a
   `finally`, so a config cleanup that throws still leaves them restored.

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
   5. Links to a directory, to nothing, to itself, to a device and to `/`.
   6. A write into directories the session makes, behind a link.
   7. A chain of 40 links is followed to its file, and one of 41 is not.
   8. A link through a directory not made yet, then `..`, to a file in the
      worktree. The session makes the directory; the file is not deleted.
   9. A file in a directory that cannot be searched when the session starts.
      The session opens the directory and writes; the file is not deleted.
   10. The role file's directory as a link to a directory not made yet,
       directly and through a second link.
   11. A directory link into itself: the link is kept, and following it ends.
2. The code before the review fix fails items 5 to 7, one with a
   `NullPointerException`.
3. 12 deliberate changes to the new code, one at a time, were each caught by
   a test. One other was not: a check that keeps a named pipe from being
   read, which git cannot commit.
4. After the second review, 7 changes to the fixed lines were each caught.
   Two of them never end, and the test's 2-second limit fails them.
5. `projects/miniforge/test/.../role_link_session_integration_test.clj`
   runs whole sessions. It is a project test because each takes longer
   than a component test may (rule 310).
   1. The implement role file links to the project's `.cursor/mcp.json`,
      which holds `{}`. Whether or not the agent writes through the link,
      the config is `{}` after cleanup. With the old order it is deleted.
   2. A JVM started in a directory holding `repo -> real`, where
      `real/.miniforge` links to `generated`, not made yet, records the
      file behind the link from the workdir `repo`. The code before the
      fix throws a `NullPointerException`.
6. `artifact_session_restore_test.clj`: the session swaps
   `.codex/config.toml` for a directory and rewrites a role file. Cleanup
   throws, and the role file has its old bytes. Without the `finally` it
   keeps the session's.

## Deployment Plan

Merge to main. Nothing to configure.

## Related Issues/PRs

1. #2849: the issue. Its first item, the context cache, has a PR of its own.
2. #2828: role files put back after a session.

## Checklist

- [x] Added tests.
- [x] No default behavior changes for a repository without such a link.
