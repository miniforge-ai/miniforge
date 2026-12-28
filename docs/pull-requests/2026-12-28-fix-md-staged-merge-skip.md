<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(tasks): the hook's Markdown step skips a merge commit

## Overview

`fmt/md-staged`, the pre-commit hook's Markdown step, now does nothing while a merge is in progress, as
`lint/stratum-staged` and `bb commit-budget` already do. It uses the same check, `commit-budget/merge-in-progress?`,
and prints a catalog message (`:fmt/merge-skipped`) saying it skipped.

## Motivation

A merge commit stages every file the merged-in branch brings. Those files were formatted and checked on their own
PRs. Outside a merge, the step wraps long lines and runs `markdownlint --fix` on each fully staged file, then stages
the result. On a merge it did the same to the incoming files, so it could put formatting changes the merging author
never made into the merge commit. It also failed a merge of main when main itself held Markdown lint errors, which
blocked unrelated branches until main was fixed.

The trade-off is the one `lint/stratum-staged` already makes: Markdown the merging author edits while resolving a
conflict is not formatted by the hook on that commit. The next commit that touches the file formats it.

## Changes in Detail

1. `tasks/fmt.clj`: `md-staged` checks `commit-budget/merge-in-progress?` first. During a merge it prints
   `:fmt/merge-skipped` and returns before listing staged files, so no file is read, fixed or restaged. Otherwise it
   runs as before. `fmt` now requires `commit-budget`, which requires only `babashka.process` and `clojure.string`.
2. `tasks/config/bb-tasks/messages/system.edn`: new message `:fmt/merge-skipped`.

## Testing Plan

1. `test-markdown-is-left-alone-during-a-merge` in `development/test/staged_test.clj`: in a scratch repository, a
   `git merge --no-ff --no-commit` brings a changed `notes.md`. `fmt/md-staged`, run in its own bb process with a
   stub `markdownlint` on PATH, exits 0, prints the skip message, and never calls `markdownlint`.
2. Mutant: the merge check replaced by `false` fails the test (2 failures). Restored, `staged-test` passes: 7 tests,
   26 assertions, 0 failures.
3. The existing Markdown tests in `staged-test` cover the non-merge path and still pass. `task-messages-test` passes
   with the new key.
4. clj-kondo: 0 errors, 0 warnings on both changed Clojure files.

## Deployment Plan

No deployment step. The hook reads `tasks/fmt.clj` from the checkout it runs in.

## Related Issues/PRs

1. #3566 fixed the two Markdown lint errors on main that failed merges of main through this step.
2. `lint/stratum-staged` added the same merge skip; its docstring gives the reasons.

## Checklist

1. [x] Test with a real merge, and a mutant that fails it.
2. [x] Message from the task catalog.
3. [x] clj-kondo and markdownlint clean.
