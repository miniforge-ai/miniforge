<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(compliance-scanner): count untracked files in the dirty-tree check

## Overview

PR #2943 makes `compliance-scanner/execute!` refuse a dirty tree before any rule runs
(`execute-git/clean-tree?`). That check leaves out untracked files, because the workflow's plan phase
writes its report and work spec into the repo before execute runs. The run can still overwrite an
untracked file and then lose it:

1. An untracked file at a rule's PR doc path, `docs/pull-requests/<date>-fix-<category>-<title>.md`,
   is overwritten and committed on the rule's branch. The next rule's checkout of `origin/main`
   deletes it from the tree. A failed run earlier the same day leaves such a file.
2. `execute!` patches whatever files its plan names. A plan made from another HEAD can name a file
   that is untracked in this tree. That file is committed with its fix and deleted the same way.

The byte restore in #2943 covers only patched files, and only when a PR doc is refused after
patching, so it covers neither case. This PR counts untracked files as dirty, leaving out the plan
phase's own outputs.

A plan from the scan itself does not name untracked files. Content-scan rules read the files
`repo-index/build-index` lists from `git ls-tree -r HEAD`, and the exceptions-as-data walk is never
auto-fixable.

## Motivation

Issue #2963, found while tracing #2943's dirty-tree check. It was left out of #2943 to keep that PR
under the line budget.

## Layer

Domain: the `compliance-scanner` component only. Stacked on #2943: the base branch is
`fix/pr-doc-symlink-guard`, to be retargeted to `main` once #2943 merges.

## Changes in Detail

1. `execute_git.clj`: `clean-tree?` runs
   `git status --porcelain --untracked-files=normal -- ':(exclude).miniforge' ':(exclude)docs/compliance'`.
   `--untracked-files=normal` is explicit, so a `status.showUntrackedFiles=no` config cannot turn the
   check off. `.miniforge/` and `docs/compliance/` hold the plan phase's report and work spec.
2. `execute.clj`: the `dirty-refusal` and `execute!` docstrings name untracked files.
3. Messages: `:execute/dirty-tree-refused` names untracked files.

## Behavior Changes

1. `execute!` refuses a repo holding an untracked file outside `.miniforge/` and `docs/compliance/`,
   and runs no rule. Commit, stash (`git stash -u`) or ignore the file first.

## Known Limits

1. Ignored files do not appear in `git status`. A plan naming an ignored file would patch it, but
   `git add` refuses ignored paths, so the fix would stay in the tree uncommitted.
2. Nothing under `.miniforge/` or `docs/compliance/` is checked, tracked or untracked. Before this PR
   a change to a tracked file there made the tree dirty. Neither directory holds a file the scan fixes,
   and the run writes no PR doc there.

## Testing Plan

1. `pr_doc_refusal_test.clj`, `clean-tree-reads-changed-and-untracked-files-test`: an untracked entry
   (`?? new.clj`) is dirty, and the status call carries the new flags and exclusions.
2. `execute_repo_config_test.clj`, `test-execute-refuses-an-untracked-file`, on a real repository with
   a bare origin:
   1. The file the plan fixes is untracked: the run is refused as `:dirty-tree`, opens no PR, and the
      file keeps its text.
   2. An untracked file sits at the rule's PR doc path: the same.
   3. Only the plan phase's report and work spec are untracked: the fix runs and opens its PR.

### Results

All `compliance-scanner` and `workflow-compliance-scanner` test namespaces, plus the cli's `scan-test`: 196 tests, 847
assertions, 0 failures, 0 errors.

### Mutants

Each mutant was applied in memory and `pr-doc-refusal-test` and `execute-repo-config-test` were run (baseline: 9 tests,
60 assertions, all passing). Each was killed:

1. U1, untracked files not counted: 10 failures.
2. U2, plan outputs not left out: 5 failures.

## Deployment Plan

None.

## Related Issues/PRs

1. #2963: the issue this fixes.
2. #2943: the dirty-tree check and byte restore this extends.

## Checklist

- [x] An untracked file the run would write refuses the run
- [x] The plan phase's own outputs do not
- [x] One mutant per change, each killed
