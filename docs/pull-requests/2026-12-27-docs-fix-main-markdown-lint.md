<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# docs: fix two Markdown lint errors on main

**Branch:** `docs/fix-main-markdown-lint`
**Base:** `main`

## Overview

Two Markdown files on main fail markdownlint. This change fixes both and
changes no wording.

1. `docs/configuration.md` line 83 is 122 characters, past the 120 limit
   (MD013). It is split into two lines.
2. Line 20 of `docs/pull-requests/2026-12-26-refactor-stop-writing-cursor-config.md`
   starts with `#3543`, which markdownlint reads as a heading with no space
   after the hash (MD018). It now starts with `PR #3543`.

## Motivation

CI's Markdown step reports findings without failing, so both files merged. The
pre-commit hook's Markdown step runs `markdownlint --fix` on every Markdown file
a commit stages, and during a merge that includes every file the merge brings
in. A merge of main into a branch therefore fails the hook on these two files,
and `--fix` turns line 20 into a second top-level heading. With both fixed, a
merge of main passes that step.

## Testing

1. `markdownlint -- docs/configuration.md docs/pull-requests/2026-12-26-refactor-stop-writing-cursor-config.md`
   exits 0.
2. `markdownlint` on this file exits 0.
