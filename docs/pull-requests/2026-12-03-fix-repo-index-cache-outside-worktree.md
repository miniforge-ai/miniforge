<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(repo-index): keep the index cache out of the working tree

## Overview

The repo index cached itself at `<repo-root>/.miniforge/index/<tree-sha>.edn`.
In a task worktree that is an untracked file, so miniforge treated it as
agent work. The cache now lives in the repository's git common directory, at
`<git-common-dir>/miniforge/index/`. Git never tracks files there. All
worktrees of a repository share the cache, and it keeps the 20 newest
indexes.

## Motivation

Found in the issue 2378 qualification rerun on the Codex backend, in a
repository that does not gitignore `.miniforge/`.

1. The rules judge (`policy-verify`) received the cache file as the only
   changed file in every round, about 55k tokens per call. It never judged
   `hello.py`, the file the agent wrote.
2. The file collector counted the cache as agent-written. A cancelled run
   whose agent wrote nothing reported `:files-created 1`.
3. The persisted task commit includes untracked files, so the cache could
   reach the task's branch and its pull request.

Miniforge's own repository gitignores `.miniforge/`, so dogfooding on it
never showed this.

## Changes in Detail

1. `storage/git-common-dir` reads `<repo-root>/.git`, with no git
   subprocess:
   - A directory is the common dir.
   - A file holds `gitdir: <path>`; a relative path is resolved against the
     root. A `commondir` file in that gitdir names the common dir, as git
     writes for a linked worktree. Without one, the gitdir is the common
     dir, as for a submodule.
   - No `.git` entry gives nil. Nothing is cached then, and the index is
     rebuilt instead.
2. `save-index` and `load-index` use `<common-dir>/miniforge/index/`.
   After a save, files beyond `max-cached-indexes` (20) are deleted, oldest
   first. Before, task worktree deletion removed their caches; one shared
   directory would otherwise grow without bound.
3. `build-index` rebinds `:repo-root` on a cache hit to the checkout it
   was asked about. Worktrees share the cache, so a hit can be another
   worktree's index of the same tree. `get-file` and the search index read
   files through `:repo-root`, and without the rebind they would read the
   other checkout, or fail once it was deleted.
4. `cached-index` only called `load-index`, so it is removed. The interface
   calls `load-index` directly. `storage.clj` drops from five layers to
   three.

## Testing Plan

`storage_test.clj`, rewritten for the new location:

1. Round trip, and no temp file left after a save, a failed move, or a
   failed write.
2. The cache is written under `.git`, and nothing else appears in the
   working tree.
3. A linked worktree's `.git` file resolves through `commondir` to the main
   `.git` directory and shares its cache.
4. A relative gitdir without `commondir` resolves to that gitdir.
5. Outside a git repository nothing is written, and save and load return
   nil.
6. A real `git init` plus `git worktree add`: the resolved directory equals
   `git rev-parse --path-format=absolute --git-common-dir`.
7. The cache keeps the 20 newest files and deletes the oldest.
8. Two real worktrees at one tree: the second `build-index` is a cache
   hit, and its `:repo-root` names the second worktree. Without the rebind
   this fails.

`storage-test`, `interface-test` and `search-lex-test` under the shared JVM
lock: 0 failures.

## Deployment Plan

Existing caches under `<repo>/.miniforge/index/` are no longer read. The
first index of each tree is rebuilt once. The old directory can be deleted;
the main miniforge checkout holds 117 files (36 MB) there.

## Related Issues/PRs

1. Refs #2378 (defect 3 of the 2026-12-04 rerun).

## Checklist

- [x] Cache written outside the working tree
- [x] Linked worktrees and submodules resolve their common git dir
- [x] Cache size bounded
- [x] Real git check
