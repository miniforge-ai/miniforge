<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(lint): pin stratum-lint at its new repository's first commit

## Overview

Moves both `stratum-lint` pins from `ccde3a1` to `9b7226e`, and updates the one test that depends on the old
`--fix` behavior.

## Motivation

`miniforge-ai/stratum-lint` starts again from a new repository with a new history. The old commit does not exist
there. A machine that has not cached the old checkout could not fetch the linter, so its pre-commit hook would fail.

## Changes in Detail

1. `tasks/stratum/resources/config/stratum.edn`: `:stratum/revision` is now `9b7226e`.
2. `.github/workflows/oss-improvement.yml`: the lint checkout's `ref` is now `9b7226e`. `catalog_workflow_test`
   requires the two to match.
3. `tasks/stratum_lint_files_test.clj`: the fixable fixture now has a stale tag, not a missing one.

The new commit also carries two linter changes made since `ccde3a1`:

- `--fix` no longer adds `^{:stratum n}` to a def that has none. It still corrects a tag that is already there.
  The old fixture relied on the added tag.
- `--require-headings` adds the opt-in check SL010. Miniforge does not pass the flag, so nothing here changes.

The rules that run without a flag are the same, so no file gains or loses a finding.

## Testing Plan

1. The new repository's CI passes on `9b7226e`: `check`, `check-rust`, `check-clojure` and `check-swift`.
2. Compared `clojure/src` at `ccde3a1` and `9b7226e` line by line for the statements above.
3. CI here runs `catalog_workflow_test`, which checks that the two pins match.
4. Not run: `bb test:stratum-lint-files` and `bb pre-commit`. Both need the tool under its final name, and CI does not
   run the first one.

## Deployment Plan

Merge only after the new repository has the name `miniforge-ai/stratum-lint`. Until then `9b7226e` does not
resolve. After the merge, run `oss-improvement.yml` by hand with `lint_probe` set to check that the workflow's
token can read the new repository.

To roll back, revert this change and give the old repository its name back.

## Related Issues/PRs

- Previous pin change: `2026-08-06-fix-bump-stratum-lint-pin-sl16-described-headings.md`

## Checklist

- [x] Both pins hold the same commit
- [x] No other file pins the old commit
- [ ] The new repository has its final name
