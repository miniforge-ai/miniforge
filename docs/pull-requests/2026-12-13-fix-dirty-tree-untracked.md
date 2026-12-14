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
phase's own outputs. Changes to tracked files are checked everywhere, as before, and the rule's commit
takes only its own paths, so a staged change cannot ride along in its PR. A commit git refuses is
undone like a refused PR doc: before, the run pushed the rule's branch with no commit on it and
reported the failed `gh pr create` as a PR, and the patched files stayed modified for the next rule.
After a commit, the push was not checked either, and a `gh pr create` that prints no URL, as for a PR
that already exists or a branch that was never pushed, gave `:pr-url ""`, which `execute!` counted as
a PR, since "" is truthy. Both are now refusals.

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

1. `execute_git.clj`: `clean-tree?` runs two checks, and the tree is clean when both print nothing:
   1. `git status --porcelain --untracked-files=no`, #2943's check of tracked files, staged or not,
      unfiltered.
   2. `git status --porcelain --untracked-files=normal -- ':(exclude).miniforge' ':(exclude)docs/compliance'`.
      Its tracked lines repeat the first check's, so only its untracked lines add to it.
      `--untracked-files=normal` is explicit, so a `status.showUntrackedFiles=no` config cannot turn the
      check off. `.miniforge/` and `docs/compliance/` hold the plan phase's report and work spec.
2. `execute.clj`: `commit-and-open-pr!` is split in two:
   1. `commit-rule!` stages and commits with `-- <patched files> <PR doc>`, so only those paths are
      committed, whatever else is staged. It returns false when `git add` or `git commit` exits
      non-zero, after resetting the index to HEAD and putting the PR doc back as HEAD has it, or
      deleting it.
   2. `push-and-open-pr!` pushes and opens the PR, and runs only after a commit. When git does not
      push the branch, it returns a `:push-failed` anomaly and does not run `gh`. When `gh pr create`
      prints no URL, it returns a `:pr-failed` anomaly naming the branch it pushed, which stays on the
      remote. Either takes the PR's place: `fix-and-pr-for-rule!` adds it to `:files-refused` and
      counts nothing, and the outcome has no `:pr-url`, so `execute!`'s `filterv :pr-url` leaves it out
      of `:prs`.
   `fix-and-pr-for-rule!` handles a false `commit-rule!` as it handles a PR doc refused after
   patching: `commit-refusal` joins `:files-refused`, each patched file is restored
   (`restore-patched!`), and a file not restored adds the `rollback-refusal` on which `execute!` stops
   (`halts?`). The `dirty-refusal` and `execute!` docstrings name untracked files.
3. Messages: `:execute/dirty-tree-refused` names untracked files; `:execute/commit-failed`,
   `:execute/push-failed` and `:execute/pr-failed` are new;
   `:execute/rollback-failed` names a failed commit too.

## Behavior Changes

1. `execute!` refuses a repo holding an untracked file outside `.miniforge/` and `docs/compliance/`,
   and runs no rule. Commit, stash (`git stash -u`) or ignore the file first.
2. A rule whose fix git does not commit opens no PR, pushes nothing, and leaves its files as they were,
   with a `:commit-failed` refusal.
3. A rule whose branch git does not push is a `:push-failed` refusal, and its fix stays committed on
   the local branch. A rule whose PR `gh pr create` does not open is a `:pr-failed` refusal, and its
   branch stays pushed; delete it or open the PR by hand. Neither is a PR, and neither counts its fixes.

## Known Limits

1. Ignored files do not appear in `git status`. A plan naming an ignored file patches it, but `git add`
   refuses ignored paths, so the rule's commit fails and is undone: nothing from that rule is committed,
   where before its other files were. A plan from the scan names only tracked files.
2. Untracked files under `.miniforge/` and `docs/compliance/` are not checked. Neither directory holds a
   file the scan fixes, and the run writes no PR doc there.

## Testing Plan

1. `pr_doc_refusal_test.clj`, `clean-tree-reads-changed-and-untracked-files-test`: a tracked change
   (`M regular.clj`) in the first check and an untracked entry (`?? new.clj`) in the second are each
   dirty, a failed `git status` is dirty, and the two calls carry their flags and exclusions.
2. `execute_repo_config_test.clj`, `test-execute-refuses-a-dirty-tree`, on a real repository with a
   bare origin:
   1. The file the plan fixes is untracked: the run is refused as `:dirty-tree`, opens no PR, and the
      file keeps its text.
   2. An untracked file sits at the rule's PR doc path: the same.
   3. A new file staged under `.miniforge/`, or an unstaged edit to a tracked file under
      `docs/compliance/`: the same.
   4. A staged `notes.txt`, with `clean-tree?` stubbed to pass it: the PR opens, and no commit holds
      `notes.txt`.
   5. Only the plan phase's report and work spec are untracked: the fix runs and opens its PR.
3. `execute_repo_config_test.clj`, `test-execute-refuses-a-fix-git-does-not-commit`: a plan naming a
   file `.gitignore` lists ends with one `:commit-failed` refusal, no PR, no new commit, no branch on
   the origin, a clean `git status --untracked-files=all`, and the file's text back.
4. `pr_doc_refusal_test.clj`, `a-fix-git-does-not-commit-is-undone-test`, with git stubbed so `git add`
   fails: both rules' files are put back, their PR docs deleted, nothing pushed, and each rule refused.
   With the restore refused too, the run ends after the first rule with a `:rollback-failed` refusal.
   The git stubs here and in `symlink_test.clj` now return a result map, as `git!` does.
5. `pr_doc_refusal_test.clj`, `a-pr-gh-does-not-open-is-refused-test`, with `gh` stubbed to print no
   URL: one `:pr-failed` refusal naming the pushed branch, no PR, nothing counted, and the push made.
   With git stubbed so the push fails: one `:push-failed` refusal naming the branch, no PR, nothing
   counted, and `gh` not run.

### Results

All `compliance-scanner` and `workflow-compliance-scanner` test namespaces, plus the cli's `scan-test`: 199 tests, 875
assertions, 0 failures, 0 errors.

### Mutants

Each mutant was applied in memory and `pr-doc-refusal-test` and `execute-repo-config-test` were run (baseline: 12 tests,
84 assertions, all passing). Each was killed:

1. D1, tracked changes filtered with the plan outputs: 9 failures.
2. D2, untracked files not counted: 10 failures.
3. D3, plan outputs not left out: 4 failures.
4. D4, the rule's commit takes the whole index: 1 failure.
5. C1, a failed commit taken as done: 10 failures.
6. C2, the files not put back after a failed commit: 4 failures.
7. C3, the PR doc left after a failed commit: 2 failures.
8. C4, the index not reset after a failed commit: 1 failure.
9. P1, a blank PR URL counted as a PR: 2 failures, 1 error.
10. P2, a failed push taken as done: 4 failures, run after the push check landed (baseline then: 12 tests, 88 assertions).

## Deployment Plan

None.

## Related Issues/PRs

1. #2963: the issue this fixes.
2. #2943: the dirty-tree check and byte restore this extends.

## Checklist

- [x] An untracked file the run would write refuses the run
- [x] The plan phase's own outputs do not
- [x] Tracked changes are checked unfiltered, and the rule's commit takes only its own paths
- [x] A failed commit is undone and refused, with nothing pushed
- [x] A branch git did not push, or a PR `gh` did not open, is refused, not counted
- [x] One mutant per change, each killed
