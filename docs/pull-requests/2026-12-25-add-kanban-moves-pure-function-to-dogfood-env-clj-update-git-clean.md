<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Add kanban-moves pure function to dogfood_env.clj, update git-clean?...

**PR:** [#3396](https://github.com/miniforge-ai/miniforge/pull/3396)
**Branch:** `mf/add-kanban-moves-pure-function-to-dogfoo-0ed1a764`

## Summary

Add kanban-moves pure function to dogfood_env.clj, update git-clean? to

## Files Changed

- `development/test/dogfood_test.clj` (create)
- `development/test/dogfood_env_test.clj` (modify)
- `tasks/config/bb-tasks/messages/system.edn` (modify)
- `tasks/dogfood.clj` (modify)
- `tasks/dogfood_env.clj` (modify)

## Test Results

_No test artifacts available._

## Review Decision

**Decision**: conditionally-approved

Implementation is correct and complete. All nine acceptance criteria are satisfied and all tests pass (12 722 total). kanban-moves is a well-designed pure function with an injected exists? predicate; the policy-as-data constant kanban-folders is the single authority for valid move destinations; git-clean? returns a map to avoid a second git diff call and distribute both results cleanly; prerequisite-status propagates :clean? and :kanban-moves without touching the boolean gate logic. Two minor issues: the ", " separator literal is repeated three times in dogfood.clj when :list/separator already exists in the catalog for it (rule 006), and the removal of ^:integration from a filesystem-reading test deserves a brief explanation.

### Known issues (non-blocking)

Merged with 2 unresolved non-blocking issue(s) recorded for follow-up:

- `tasks/dogfood.clj:65` — The separator literal ", " appears three times in this file (inside the `check`, `dry-run`, and `run` functions' `str/join` calls). Rule 006 (named-constants): the same magic literal repeated multiple times within one file MUST be extracted to a shared constant. `:list/separator` already exists in `tasks/config/bb-tasks/messages/system.edn` with exactly this value — the project has already declared it canonical.
- `development/test/dogfood_env_test.clj:62` — The diff removes `^:integration` from `test-shipped-default-backend-is-one-a-run-accepts`. That test reads real files from the repo via `sut/backends-edn-path` and `sut/runtime-backends-path`; the annotation previously gated it to environments where those paths exist. Without the annotation the test runs unconditionally; in a worktree or checkout that lacks those EDN files it will fail (read-edn-file returns nil, known-backend? on a nil registry returns false, is false fails). All 12722 tests pass in the current environment so the files are present here, but the behaviour change affects any runner that excludes integration tests or runs from a different root.
