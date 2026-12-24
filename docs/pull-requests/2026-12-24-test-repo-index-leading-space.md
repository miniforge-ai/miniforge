<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test(repo-index): an entry's leading space is kept

## Overview

Adds one case to `repo-index.build-index-test/a-committed-symlink-is-not-indexed-test`: a regular file `link.txt`
beside a link `link.txt` to a file outside the repository. The index holds `link.txt` under its own name, and the
link is skipped. Test only; no source changes.

## Motivation

Copilot's review of #3270 found that the first version of `scanner-git/parse-ls-tree-line` matched `\s+` before the
path. That ate a leading space, so `link.txt` was indexed as `link.txt`, and reads followed the link. d51398907 fixed
the parser before #3270 merged: it matches the literal tab after the size field. The finding asked for this two-entry
case as a regression test, and #3270 merged without it. On the code before #3270 the same tree indexes `link.txt`
twice, and `get-file` returns the outside file.

## Changes in Detail

1. `components/repo-index/test/ai/miniforge/repo_index/build_index_test.clj`: the leading-space case. It asserts
   the index paths `[" link.txt" "a.txt"]`, `:files-skipped` `[{:path "link.txt" :reason :symlink}]`, and that no
   read returns the outside file's text.

## Behavior Changes

None.

## Known Limits

None.

## Testing Plan

1. Run `repo-index.build-index-test` under babashka.
2. Mutant M9: `parse-ls-tree-line` matching `\s+` instead of the tab before the path.

## Results

1. `build-index-test`: 2 tests, 41 assertions, 0 failures.
2. M9 fails the new case (2 failures).

## Deployment Plan

No configuration or migration.

## Related Issues/PRs

1. #3270: agent context reads stay inside the worktree. Review thread `discussion_r5041906976`.

## Checklist

1. [x] Test with a mutant.
