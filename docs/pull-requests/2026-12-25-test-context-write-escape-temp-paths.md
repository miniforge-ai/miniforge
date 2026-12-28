<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test(mcp-context-server): check escaped writes inside the test's own temp dir

## Overview

The context-write escape test checked two fixed host paths:
`/tmp/abs-escape.clj` and `escape.clj` in the system temp dir. If either
file existed, the test failed, whatever the code under test did. The test
now places the worktree inside its own temp dir and checks escaped writes
there, under names no other run shares. The fixture deletes that dir.

## Motivation

On 2026-12-25 a deliberate-breakage run, with the write guard turned off
in a scratch copy, left both files on the host. After that, every
pre-commit hook on the host failed this test, on every worktree, until
someone removed them by hand. A test whose result depends on files that
other runs leave behind does not test the code.

## Changes in Detail

1. `context_cache_test.clj`: `handle-context-write-rejects-path-escapes-test`
   is now `test-context-write-refuses-paths-outside-the-worktree`, named
   for its behavior per `testing/standards`.
   1. The worktree is `worktree/` inside the fixture's temp dir.
   2. The `..` case writes `../escape.clj` and checks that the temp dir
      holds no `escape.clj`.
   3. The absolute-path case writes to an absolute path in the temp dir,
      outside the worktree, and checks that no file is there.
   4. The `testing` strings follow the "given … → …" form.
2. The test still goes through `handle-context-write`, the public
   handler, not the guard helper, so a later move of the guard into a
   shared helper does not change it.

No source file changes.

## Testing Plan

1. `ai.miniforge.mcp-context-server.context-cache-test`: 34 tests, 95
   assertions, 0 failures.
2. Two mutants of `context_cache/read_write.clj`, each killed:
   1. `within-write-root?` always true.
   2. `resolve-write-path` joins an absolute path to the worktree.
3. After the mutant runs, neither `/tmp/abs-escape.clj` nor the system
   temp dir's `escape.clj` exists: a broken guard writes only inside the
   test's temp dir.
4. The changed test takes at most 10.9 ms over three timed runs, below
   the 100 ms line for brick tests.

## Deployment Plan

Test-only. Nothing to deploy.

## Related Issues/PRs

1. The incident: two stray files from a breakage run failed every
   pre-commit hook on the host until removed. The run that wrote them no
   longer runs this test.
2. The queued branch `feat/context-edit-tool` moves the guard check from
   `handle-context-write` into a shared helper and does not touch this
   test file. This test calls `handle-context-write`, so the two can land
   in either order.

## Checklist

1. The test checks only paths inside its own temp dir.
2. Both escape cases still go through `handle-context-write`.
3. Mutants of the guard are killed.
4. No file outside the test's temp dir is written, even with the guard
   broken.
