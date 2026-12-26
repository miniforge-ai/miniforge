<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(implement): every round reads the files in scope from the worktree

## Overview

The implement phase now reads a task's files in scope at the start of every
round. Before, the first round's files and context pack were stored in the
execution context and handed to every later round: a retry after a gate
denial, and a redirect from verify or review. A later round's agent was shown
the files as they were before its task began, not as the round before it left
them.

## Motivation

In a dogfood run on 2026-12-26, verify's first round failed and sent the task
back to implement. The second round's agent read a file with the context
server's `context_read` tool and got the content from before round 1. It
wrote "The worktree is at the original state — all changes must be
re-applied" and applied an edit. A shell command then showed the changes on
disk, and it wrote "The source changes are on disk. The mcp context cache was
stale."

The old content reached the agent two ways:

- The prompt's existing-files section, built from `:task/existing-files`.
- The context server's pre-populated cache. The implementer session writes
  `:task/existing-files` to it, and `load-cache!` stamps those entries with
  the files' current modification times, so the server returned the old
  content as fresh and never read the disk.

`enter-implement` stored the first round's files as `:execution/cached-files`
and its context pack as `:execution/pack-context`, and kept each once set.
`build-implement-task` reused the stored pack, and `resolve-existing-files`
returned the stored files before it looked anywhere else.

## Changes in Detail

1. **`build-implement-task` builds the context pack and loads the files on
   every round.** The repo index lists files from `HEAD` and reads their
   contents from the worktree, so a round sees the previous round's edits to
   committed files.
2. **`enter-implement` no longer stores the files or the pack.** It still
   resolves `:execution/task-base-refs` once and carries them, so the artifact
   collector, the `:no-secrets` gate and later persistence measure the change
   from the same base.
3. **`resolve-existing-files` has no cache to read.** A governed run reads the
   files from the capsule's checkout, and a host run from the context pack or
   the disk, as before.
4. **The codex pin step that removed the previous round's pin is gone.** It
   existed because the stored files held that pin. Files read fresh never hold
   it: its path, `.miniforge/codex-consider.md`, never exists on disk
   (`codex-pin/pin-path`).

5. **The task no longer carries `:task/repo-index` or `:task/context-pack`.**
   Only the stored pack was built from them; nothing else in the workspace
   reads them. `assoc-optional-task-fields` still adds `:task/repo-map` and
   `:task/knowledge-context`.

The `context-pack` require in `implement.clj` is removed with the code that
used it.

## Testing Plan

- A new integration test, `implement-round-files-test`, builds a git repository
  in a temp directory with one committed file in scope. It runs implement's
  enter with the agent stubbed, changes the file on disk, then runs enter again
  on the context the first round returned. The agent's task carries the
  committed content in round 1 and the changed content in round 2.
- With `implement.clj` and `implement_context.clj` as they are on main, the
  new test fails: round 2 gets the committed content.
- The new test with the implement, implement retry, capsule checkout and codex
  pin tests: 91 tests, 393 assertions, 0 failures.
- stratum-lint and clj-kondo report nothing on the changed files.
- The pre-commit hook's test run.

## Performance Impact

Every implement round after the first now builds the context pack again. On
this repository `build-context-pack` takes 7 to 9 seconds, which round 1
already spent. An implement round's agent call takes minutes.

## Deployment Plan

Nothing to deploy. A run started on a build with this change reads its files
on every implement round.

## Related Issues/PRs

- None.

## Checklist

- [x] Context pack and files read on every round
- [x] Stored files and pack removed, task base refs still carried
- [x] Regression test over two rounds and a real worktree
