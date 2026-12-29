<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(mcp-context-server): move the protected check's link and git code to its own namespace

## Overview

The context server's `context-cache.protected` namespace decides which paths `context_write` and `context_edit`
refuse. The part of it that follows links and asks git where the metadata is (`landing`, `git-dirs`, `git-lines`
and their constants) moves, unchanged, to a new namespace, `context-cache.git-dirs`. The protected tests' helpers
move, unchanged, to a new test namespace, `context-protected-fixtures`. Behavior does not change.

## Motivation

1. stratum-lint's `--fix` sets each definition's layer from the references in its own file. With those layers,
   `protected.clj` and `context_protected_test.clj` each use four, one more than the limit of three (SL003), so a
   commit that changes either file must split it first.
2. The next change to the server's git, which makes it drop git-env's list of repository variables, edits
   `git-lines`. This PR makes the split on its own, with nothing else in it, so a reviewer can check that it only
   moves code.

## Changes in Detail

1. New `bases/mcp-context-server/src/ai/miniforge/mcp_context_server/context_cache/git_dirs.clj` holds what
   moved from `protected.clj`, each form's text unchanged:
   1. Constants: `max-links`, `git-deadline-ms`, `git-dir-args`, `git-dir-count` and `repository-env-vars`.
   2. Functions: `in-repository?`, `landing`, `git-lines` and `git-dirs`.
   3. `landing` and `git-dirs` become public, because `protected` calls them. The rest stay private.
   4. Two layer labels change, as `--fix` sets them: `landing` from 0 to 1, since it reads `max-links`, and
      `git-dirs` from 1 to 2, since it calls `landing`.
   5. The namespace gets a docstring and a rich comment.
2. `protected.clj`:
   1. It requires the new namespace as `git-dirs`.
   2. Its four calls name `git-dirs/landing` (three) and `git-dirs/git-dirs` (one), and the `linked-config?`
      docstring names `git-dirs/landing`.
   3. The `TimeUnit` import, used only by `git-lines`, is removed.
   4. The namespace docstring adds one sentence naming `git-dirs`.
   5. The other labels are unchanged.
3. `context_cache.clj`: the namespace docstring's list of `context-cache.*` namespaces adds `git-dirs`.
4. New `bases/mcp-context-server/test/ai/miniforge/mcp_context_server/context_protected_fixtures.clj` holds the
   test helpers that moved from `context_protected_test.clj`, each form's text unchanged: `*base*`,
   `no-attributes`, `git!`, `context-write`, `refused?`, `serve!`, `file`, `with-repository`, `content` and
   `link!`.
   1. All but `*base*` become public, because the tests call them.
   2. One label changes, as `--fix` sets it: `serve!` from 1 to 0, since it uses nothing in its file.
   3. The namespace gets a docstring and a rich comment.
5. `context_protected_test.clj`:
   1. It refers the helpers from the fixtures namespace.
   2. The deadline case redefines `#'git-dirs/git-deadline-ms`, where the var now is, in place of
      `#'protected/git-deadline-ms`.
   3. The five tests' labels change from 2 to 0, as `--fix` sets them, since they now call nothing in their
      file. Their bodies are unchanged.
6. Layers after the move: `git_dirs.clj`, `protected.clj` and the fixtures namespace use three each (0 to 2), and
   the test namespace uses one.
7. Two commits, each under the 200-line commit budget, since a move counts its lines twice, once removed and once
   added. The first moves the test helpers (118 reportable lines); the tests still redefine
   `#'protected/git-deadline-ms` there. The second moves the source and points that case at `git-dirs` (179). The
   PR is 297 reportable lines.

## Testing Plan

1. Text: each form in `git_dirs.clj` and the fixtures namespace was compared, by name, with the same form on main,
   ignoring `defn-` against `defn` and the `:stratum` labels. All are equal. The only forms that differ from main
   are the four that Changes items 2.2 and 5.2 name.
2. JVM, root `-M:dev:test` plus `projects/miniforge/test`, on main 7d81a24c64 with this change:
   1. The context server's seven test namespaces, plus `context-read-root-integration-test` and
      `codex-session-integration-test`, which load the server's cache: 94 tests, 505 assertions, no failure, one
      error. The error is item 5's.
   2. Mutants, in memory, against `git_dirs.clj`, run with the protected tests. These ran on main fe512f0c5a.
      The one commit since then that touches the server, 7d81a24c64, reformats six of its files with cljfmt; it
      does not touch `protected.clj`, whose forms moved, or the protected tests.
      1. `landing` follows no link: 9 more failures, in `test-links-to-them-are-refused` and
         `test-metadata-git-keeps-elsewhere-is-refused`.
      2. `git-dirs` names no directory: 3 more failures; the tests that fail are the same two.
      3. `git-lines` waits 10000 ms instead of reading `git-deadline-ms`: no assertion changes, as expected. Item
         4 shows that the test's redefinition is the var `git-lines` reads.
      With the source restored, the one error of item 5 again.
3. Babashka, from the server's `bb.edn`, with `test` added to the classpath, on main 7d81a24c64:
   `context-protected-test`, 5 tests, 117 assertions, no failure, one error, item 5's. The first commit's files,
   which move only the test helpers, gave the same result on main fe512f0c5a.
4. Babashka, on main fe512f0c5a: `git-dirs` on a repository whose config includes a FIFO no process writes
   returns nil after 401 ms with `git-deadline-ms` redefined to 300, and after 2068 ms with it redefined to 2000.
5. On macOS's default case-insensitive file system, `test-links-to-them-are-refused` errors at `link!` of
   `.Cursor/cli.json`, because the earlier case's `.cursor/CLI.json` already names that file. Main's copy errors
   the same way. CI runs on Linux, whose file systems tell the two names apart.
6. Live start, on main 7d81a24c64: the server, started with `bb mcp-context-server` from
   `bases/mcp-context-server` on a scratch repository, answered `initialize`, refused `context_write` of
   `.git/config`, and wrote `src/a.clj`.
7. stratum-lint, `--fix` then a check, on the five changed Clojure files: `--fix` changes nothing and the check
   reports no finding. clj-kondo: no finding.
8. `poly check`: no error; warning 207, model-gateway unused in the miniforge project, is main's.
   `bb check:bb-classpaths` passes.

No test is added: the change moves code, and the mutants show that the existing tests reach the moved code.

## Deployment Plan

Nothing needs setting. The server's `bb.edn` already has `src` on its paths, so babashka finds the new namespace,
and no dependency changes.

## Related Issues/PRs

1. #3627 moves bb-test-runner and semantic-analyzer to git-env's list of repository variables. A later PR does the
   same for the server's git, in `git-dirs`.

## Checklist

1. [x] Each moved form's text is unchanged, apart from `defn-` to `defn` and the labels `--fix` sets.
2. [x] stratum-lint, after `--fix`, reports no finding in the changed files.
3. [x] Tests pass on the JVM and under babashka, except the one case that fails on main the same way.
4. [x] The server starts from its own `bb.edn` and refuses a write to `.git/config`.
5. [ ] Copilot review.
