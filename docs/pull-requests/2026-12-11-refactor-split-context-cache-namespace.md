<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor: split context_cache.clj into namespaces of at most three strata

## Overview

`bases/mcp-context-server/src/ai/miniforge/mcp_context_server/context_cache.clj`
(612 lines) is split into itself plus four new namespaces under
`context_cache/`. Each has at most three strata. The code is moved, not
rewritten. Behavior is unchanged. `context-cache` keeps every public var
that `server.clj` and the tests call, under the same name, so no caller
changes.

## Motivation

`context_cache.clj` declared strata 0 to 7. The pre-commit
`stratum-lint --fix` recomputes each def's stratum as its depth in the
same-file reference graph. It fails with SL003 when a file has more than
three distinct layers (rule 210). The longest chain runs from `cache-state`
through `source-root`, `resolve-source-path`, `file-mtime`, `cache-put!`,
`cache-new-files!` and `grep-with-fallback` to `handle-context-grep`: eight
layers. The gate therefore refuses any staged edit to the file.

The change waiting on this split fixes `context_read`'s offset.
`apply-offset-limit` reads `offset` as a 0-based line index, while agents
pass the Read tool's 1-based line number. An implementer that read a file
with offset 1 and wrote it back deleted line 1. That fix edits
`apply-offset-limit`, so it is a follow-up PR.

## Changes in Detail

1. Namespaces, under `bases/mcp-context-server/src/ai/miniforge/mcp_context_server/`:
   1. `context-cache` (3 strata): the five tool handlers
      (`handle-context-read`, `handle-context-grep`, `handle-context-glob`,
      `handle-context-write` and `handle-answer-peg`), the MCP response
      helpers, and the aliases in item 3.
   2. `context-cache.text` (2 strata): token estimation,
      `apply-offset-limit`, glob matching, `grep-file` and
      `format-grep-results`. All pure.
   3. `context-cache.state` (3 strata): the `cache-state` atom, the source
      and write roots, and path confinement. It also records and flushes
      misses, reads and answers, and reads and saves the cross-phase cache
      file.
   4. `context-cache.read-write` (3 strata): write-path resolution and
      confinement, file mtimes, the staleness check, `cache-put!`,
      `read-through` and `load-cache!`. `load-cache!` stamps mtimes through
      `file-mtime`, so in `state` it would sit at layer 3.
   5. `context-cache.search` (2 strata): grep and glob over the cache, the
      ripgrep and filesystem-walk fallbacks, and caching the files ripgrep
      finds.

   The namespaces depend in one direction: `read-write` uses `state` and
   `text`; `search` uses those three; `context-cache` uses all four.
2. Made public because a caller is now in another namespace:
   1. In `state`: `confined-path`, `read-cache-edn`, `source-root`,
      `persistent-cache-path`, `record-miss!`, `record-read!`,
      `record-answer!`, `cache-get`, `cached-files`, `write-root` and
      `resolve-source-path`.
   2. In `read-write`: `resolve-write-path`, `within-write-root?`,
      `cache-put!` and `read-through`.
   3. In `search`: `glob-with-union` and `grep-with-fallback`.
3. Aliases. `context-cache` re-exports the 14 moved vars that `server.clj`
   and the tests call. Each is a `(def name ns/name)`. They are
   `apply-offset-limit`, `cache-state`, `estimate-tokens`,
   `filter-cached-files`, `flush-answers!`, `flush-misses!`,
   `flush-reads!`, `format-grep-results`, `glob-matches?`, `grep-file`,
   `load-cache!`, `reset-state!`, `save-cache!` and `set-workdir!`. `cache-state` is still one `defonce`
   atom, now in `state`. The alias holds that same atom, so a test that
   resets or swaps it changes the state the handlers read. `shell-grep` and
   `shell-glob` were public but have no caller outside the file, so they
   get no alias.
4. Comments. The note on the removed `handle-submit` tool moved from above
   `record-miss!` to above `handle-answer-peg`, next to the other tool
   handlers. The `context-cache` namespace docstring lists the new
   namespaces in place of its old Layer 0 and Layer 1 summary.
5. Two `swap!` calls, in `cache-put!` and `handle-context-write`, gained the
   `state/` prefix. Their continuation lines keep their old indentation,
   six columns left of the new alignment, so each form differs from `main`
   only by the prefix.

The split is one commit. A rule 210 split cannot be sliced into smaller
commits. The gate fails any staged `context_cache.clj` above three layers,
and the file drops to three only when all four groups have left. The commit
therefore uses `MINIFORGE_COMMIT_BUDGET_OVERRIDE` (934 reportable lines;
each moved line counts once deleted and once added). The PR body needs the
`MINIFORGE_PR_BUDGET_OVERRIDE:` line for the same reason. The stratum gate
runs in its default blocking mode and passes.

## Testing Plan

1. Behavior-neutral check. A script parsed every top-level form of
   `main`'s `context_cache.clj` and of the five new files. `main` has 49
   (the ns form and 48 defs); the new files have 67 (5 ns forms, 14 aliases
   and 48 defs). Stratum
   metadata and `^:private` were stripped, `defn-` was read as `defn`, and
   the four new alias prefixes were removed. Each of the 48 original defs
   then appears exactly once, and no other form was added. 17 of the 48 are
   byte-identical to `main`.
2. Reference check. stratum-lint's own reference collector ran on the old
   and new files. Each moved def references the same defs as before. A
   reference is unqualified when its target is in the same namespace and
   alias-qualified when it is not: 46 qualified references in 20 defs.
3. stratum-lint passes on all five files, and `--fix` leaves them unchanged.
4. clj-kondo: no warnings on `bases/mcp-context-server/src` and `test`.
5. Tests: the five namespaces under `bases/mcp-context-server/test` pass,
   57 tests and 162 assertions, with no test changes. The test that
   redefines `spit` still reaches `write-edn-atomically!` in `state`: its
   "disk full" warning appears in the run.

## Deployment Plan

None. The tool handlers and the vars `server.clj` calls keep their names
and signatures.

## Known gaps

Pre-existing in the moved code, left as-is to keep this PR a move:

1. The comment above `handle-context-read` says the handlers compose
   Layer 0 and Layer 1. They now compose namespaces.
2. Several functions use a bare `try`/`catch Exception`.

## Related Issues/PRs

The same kind of split as #2771 (`tester.clj`) and #2773 (`planner.clj`).
The `context_read` offset fix in the Motivation section follows this PR.

## Checklist

1. [x] Five namespaces, each at most 3 strata
2. [x] Callers unchanged; aliases keep the old names
3. [x] Behavior-neutral check
4. [x] Tests pass
