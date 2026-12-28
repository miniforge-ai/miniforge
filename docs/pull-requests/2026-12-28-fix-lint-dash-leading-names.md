<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(tasks): clj-kondo lints a file whose name starts with a dash

## Overview

The pre-commit hook's lint step (`lint/clj-staged`) and the `:lint` gate's clj-kondo step (`lint/kondo-files`) pass
each file name to clj-kondo after `--lint`. clj-kondo reads an argument there that starts with `--` as an option,
skips it, and lints the rest, so such a file was never linted and the step passed. clj-kondo does not stop reading
options at `--`. Both steps now pass a name that starts with a dash as `./<name>`, which clj-kondo lints.

## Motivation

`clj-kondo --lint ok.clj --bad.clj` exits 0 and lints only `ok.clj`, even when `--bad.clj` holds an error.
`clj-kondo --lint ok.clj ./--bad.clj` exits 3. A name with one leading dash, such as `-bad.clj`, is linted either
way; the prefix covers both forms, so the rule stays one check.

## Changes in Detail

1. `tasks/lint.clj`: new `path-arg`, a file name as an argument clj-kondo reads as a path. A name that starts with a
   dash gets `./` before it; any other name is unchanged, so absolute paths and paths under a directory pass as
   they are.
2. `lint/clj-staged` and `lint/kondo-files` map their files through `path-arg`. `kondo-files`' cache step lints the
   workspace's source directories, whose names come from `kondo-cache-globs`, and is unchanged.
3. `development/test/staged_test.clj`: new helper `task-at` runs a bb program in a scratch directory on this
   repository's bb.edn.

## Testing Plan

1. `test-a-staged-clojure-file-named-like-an-option-is-linted`: in a scratch repository with `--bad.clj` staged,
   holding an unresolved symbol, `lint/clj-staged` exits 3 and its output names `./--bad.clj`.
2. `test-the-lint-gate-lints-a-file-named-like-an-option`: `lint/kondo-files` given `ok.clj` and `--bad.clj` exits 3
   and its output names `./--bad.clj`.
3. Mutant: `path-arg` returning the name unchanged fails both tests (4 failures). Restored, `staged-test` passes: 9
   tests, 30 assertions, 0 failures. That count is on the tree with main merged in; #3600 added one test to the same
   file.
4. End to end: in this checkout, `bb --config tasks/lint/bb.edn lint:kondo-files --zz-dash-check.clj`, the gate's
   command, exits 3 on a file of that name holding an unresolved symbol, and 0 without this change.
5. clj-kondo: 0 errors, 0 warnings on both changed files.

## Deployment Plan

No deployment step. The hook and the `:lint` gate read `tasks/lint.clj` from the checkout they run in, so each picks
up the change on its next run.

## Related Issues/PRs

1. #3507 moved `kondo-files` into `tasks/lint.clj` and made the hook's steps list renamed files.

## Checklist

1. [x] Tests for both steps, with a mutant.
2. [x] clj-kondo and markdownlint clean.
3. [x] Commit and PR under their line budgets.
