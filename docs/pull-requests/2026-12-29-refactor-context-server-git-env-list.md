<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(mcp-context-server): the write check's git runs without git-env's list of repository variables

## Overview

`context_write` and `context_edit` ask git where the worktree's metadata is (`context-cache.git-dirs`). That git
ran without six variables that make git answer for another repository, a copy written in the server. It now runs
without git-env's `repository-env-vars`, the list of 16 that the rest of the workspace uses. None of the ten added
names changes the three answers the server reads, so behavior does not change today.

## Motivation

The workspace keeps one list of these variables in git-env. #3627 moved bb-test-runner and semantic-analyzer to
it. The server kept its own copy because it starts without the workspace's dependencies. git-env has none of its
own, so the server can load it, and a name added to the list later reaches the server's git too.

## Changes in Detail

1. `context_cache/git_dirs.clj`:
   1. Requires `ai.miniforge.git-env.interface`.
   2. The private six-name `repository-env-vars` is removed.
   3. A new private `drop-repository-env!` removes git-env's `repository-env-vars` from a process builder's
      environment and returns it. `git-lines` calls it on its builder.
   4. The namespace docstring says the server's git runs without git-env's list, and that the server loads git-env
      because git-env has no dependencies.
2. `bases/mcp-context-server/bb.edn` adds `../../components/git-env/src` to its paths. The server starts from
   this file, without the workspace's dependencies. The workspace `bb.edn`'s task for the server already has
   `components/git-env/src`.
3. The base's `deps.edn` does not change: a base may not name a brick there (poly's error 112). Each project with
   the server, `miniforge`, `miniforge-core` and `miniforge-tui`, already has git-env.
4. `context_protected_test.clj` adds two tests:
   1. `test-git-env-s-list-is-dropped-from-git-s-environment`: an environment that sets every name in git-env's
      list, plus three other variables, keeps only the three after `drop-repository-env!`.
   2. `test-each-write-check-s-git-drops-git-env-s-list`: a write the server checks with git calls
      `drop-repository-env!`.

## Testing Plan

1. Before the change, on real git, `/usr/bin/git` 2.54.0: each of the ten names in git-env's list that the server did not
   remove, GIT_ALTERNATE_OBJECT_DIRECTORIES, GIT_OBJECT_DIRECTORY, GIT_IMPLICIT_WORK_TREE, GIT_GRAFT_FILE,
   GIT_INDEX_FILE, GIT_NO_REPLACE_OBJECTS, GIT_REPLACE_REF_BASE, GIT_PREFIX, GIT_SHALLOW_FILE and
   GIT_INTERNAL_SUPER_PREFIX, was set to each of 11 values in a main worktree, a linked worktree and a
   subdirectory. `git rev-parse --absolute-git-dir --git-common-dir --git-path hooks` printed the same three
   answers every time. Only GIT_DIR, GIT_COMMON_DIR and GIT_CONFIG_PARAMETERS changed them, and the server already
   removed those three.
2. A mutant that restores the six-name list in `drop-repository-env!` must fail
   `test-git-env-s-list-is-dropped-from-git-s-environment`. No real-git test is added: by item 1, a test that sets
   the ten names and reads git's answers passes under that mutant too.
3. The context server's test namespaces, plus `context-read-root-integration-test` and
   `codex-session-integration-test`, which load the server's cache, on the JVM; the protected tests under
   babashka from the server's `bb.edn`.
4. A live start of the server with `bb mcp-context-server` from `bases/mcp-context-server`, which loads git-env
   from the new path. No test reads that file: `artifact_session_command_test` checks only the `--config` path the
   agent passes, against a stub file.
5. `bb check:bb-classpaths` and `poly check`.

### Results

On #3646's 0476aa70b0 with this change. #3646's one later commit, 4adf38ae52, changes only its own doc. The
tests' git was the PATH's, `/opt/homebrew/bin/git` 2.48.1.

1. JVM, root `-M:dev:test` plus `projects/miniforge/test`: the server's seven test namespaces and the two
   integration namespaces, 96 tests, 508 assertions, no failure, one error. The error is
   `test-links-to-them-are-refused` on macOS's case-insensitive file system, which main's copy of the test gives
   too. The two new tests take 22–24 ms and 39–40 ms.
2. The six-name mutant fails `test-git-env-s-list-is-dropped-from-git-s-environment`, on the JVM and under
   babashka. With the source restored, only the known error remains.
3. Babashka, from the server's `bb.edn` with `test` added: `context-protected-test`, 7 tests, 120 assertions, no
   failure, the same one error.
4. The live start answered `initialize`, refused `context_write` of `.git/config`, and wrote `src/a.clj`.
5. `bb check:bb-classpaths` passes. clj-kondo, the cljfmt check and stratum-lint find nothing in the changed files.
6. `poly check`, in the commit hook: no error. Warning 207, model-gateway unused in the miniforge project, is
   main's. A first version also named git-env in the base's `deps.edn`, and `poly check` refused it with error 112.

## Deployment Plan

Nothing needs setting. The server's `bb.edn` gains git-env's source path, and git-env adds no dependency.

## Related Issues/PRs

1. #3646, merged as 37111f655d, moved this code to `context-cache.git-dirs`. This PR was stacked on it and now
   targets main, which is merged into this branch.
2. #3627 moved bb-test-runner and semantic-analyzer to git-env's list.

## Checklist

1. [x] Apache header on every changed Clojure file (no new file).
2. [x] The server starts from its own `bb.edn` with git-env on the path.
3. [x] The mutant that restores the six-name list fails a test.
4. [ ] Copilot review
