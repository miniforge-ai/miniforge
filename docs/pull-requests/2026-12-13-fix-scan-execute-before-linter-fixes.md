<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(cli): run the policy fixes before the linter fixes in scan --execute

## Overview

`mf scan --execute` ran the linter fixes first, then `compliance-scanner/execute!`. The linter edits sat
uncommitted while `execute!` checked out origin/main and a new branch for each rule:

1. Git carries uncommitted edits through a checkout, so a linter edit to a file a rule patches was
   committed into that rule's PR.
2. `execute!` ended on the last rule's branch, so the linter edits it did not commit ended up there, not
   on the branch the user ran the scan from.
3. With #2943's dirty-tree check, any linter edit to a tracked file would make `execute!` refuse every
   policy fix.

This PR runs the policy fixes first, has `execute!` switch the repo back to where it started, and then
runs the linter fixes there. Their edits stay on the user's branch uncommitted, as `--fix` alone leaves
them.

## Motivation

A Copilot finding on #2943. This PR merges before #2943, so `--execute` never refuses every policy fix.

## Where execute! leaves the repo

Traced on main before this change:

1. Each rule runs `git fetch origin main`, `git checkout --detach origin/main`, `git branch -D <rule
   branch>` and `git checkout -b <rule branch> origin/main`, then patches, writes the PR doc, commits and
   pushes.
2. When the last rule is done, HEAD is on that rule's branch (`fix/compliance-<category>-<title>`). The
   tree is clean when its commit succeeded. Edits made before the run stay uncommitted on that branch
   unless a rule committed them.
3. With no auto-fixable task, `execute!` runs no git command and the repo does not move.

## Layer

1. Domain: `compliance-scanner`, `execute!` and `execute-git`.
2. Application: the `cli` base, `scan` command.

The cli change depends on the component change; both are small, so they ship together.

## Changes in Detail

1. `execute_git.clj`: `start-ref` returns `[:branch name]`, with the local branch's name from
   `git symbolic-ref --quiet HEAD`, or `[:commit sha]` when HEAD is detached (exit 1). It does not use
   `rev-parse --abbrev-ref HEAD`, which gives `heads/<name>` when a tag shares the branch's name, a
   name `git switch` refuses. `return-to!` switches back with `git switch` (`--detach` for a commit).
2. `execute.clj`: `execute!` reads `start-ref` before the first rule and calls `return-to!` after the
   last. When the return fails, `:files-refused` ends with a `:fault` anomaly whose data has
   `:reason :return-failed`, with catalog message `:execute/return-failed`.
3. `scan.clj`: `run-scan` runs `execute-if-requested` first, which now returns the `execute!` result.
   The linter fixes run after it, and only when that result holds no `:return-failed` refusal
   (`return-failed?`); otherwise the scan prints `:scan/linter-fix-skipped` and runs none. `run-scan`
   then returns that refusal, unless a refused rule comes first, so `scan-cmd` exits 1. `scan-cmd`
   does not print it again, since `execute-if-requested` already did.

## Behavior Changes

1. `execute!` leaves the repo on the branch or commit it started on, not on the last rule's branch. The
   `compliance-execute` workflow ends with that phase, so no later phase reads the branch.
2. `scan --execute` commits no linter edit into a policy PR. The linter edits land on the start branch
   uncommitted.
3. When `execute!` cannot switch back, the scan runs no linter fix, says so, and exits 1, whether or
   not linting is on. Automation that checks the exit code stops there, with the repo on a policy
   branch.

## Known Limits

1. When a rule throws, for example because `gh` is not installed, `execute!` does not switch back. The
   repo stays on that rule's branch, `scan` exits 1 and runs no linter fix, as on main.
2. When a rule's commit fails, its patched files stay uncommitted, and `git switch` carries them back
   to the start branch, where the linter fixes then run on top of them. On main they were left on the
   rule's branch.
3. A scan started on a branch whose name matches a rule branch: `create-rule-branch!` deletes and
   recreates that branch from origin/main, as on main, and the return lands on the recreated branch.
4. #2943, and the fix for #2963 stacked on it, change `execute!`, `execute_git.clj` and
   `execute_repo_config_test.clj`. Each needs main merged in after this PR lands.

## Testing Plan

1. `execute_repo_config_test.clj`, `test-execute-returns-to-where-it-started`, on a real repository
   with a bare origin:
   1. A run started on branch `work` ends on `work`, with the file unpatched.
   2. With a tag named `work` beside the branch, the run still ends on branch `work`.
   3. A run started on a detached commit ends detached on that commit.
   4. With `return-to!` failing, `:files-refused` ends with the `:return-failed` refusal.
2. `scan_execute_test.clj`, `scan-cmd` with `--execute` on a real repository with a bare origin; the
   policy scan, the linters and `gh` are stubbed, `--standards` names a directory beside the repo that
   holds one rule (since #2958 a scan with no rule refuses), and the linter fix edits the file the
   policy rule patches:
   1. One PR opens, and its branch holds only the policy fix.
   2. The repo ends on `work`, and the file holds the linter edit, uncommitted.
   3. When `execute!` reports a failed return, no linter fix runs, the scan exits 1, and the return
      failure's message prints once.
3. `symlink_test.clj` records `execute!`'s git calls with `git!` stubbed; it now stubs `start-ref` and
   `return-to!` too, as it already stubs the per-rule branch setup.

### Results

The `cli`, `compliance-scanner` and `workflow-compliance-scanner` test suites (130 namespaces): 873 tests, 3297
assertions, 0 failures, 0 errors. That run predates the tag fix in `start-ref`, the merge of main and the exit
code fix. After all three, the `compliance-scanner` suite and `scan-execute-test` gave 144 tests, 489 assertions, 0
failures, 0 errors.

### Mutants

Each mutant was applied in memory and `scan-execute-test` and `execute-repo-config-test` were run (baseline: 4 tests, 19
assertions, all passing). Each was killed:

1. O1, the linter fixes run before the policy fixes, as on main: 4 failures.
2. O2, the linter fixes run after a failed return: 1 failure.
3. O3, a failed return exits 0: 1 failure.
4. O4, a failed return's message printed twice: 1 failure.
5. R1, `execute!` never switching back: 7 failures.
6. R2, a failed switch not reported: 1 failure.
7. R3, a detached start switched to as a branch: 2 failures.
8. R4, a branch start not read: 9 failures.
9. R5, the branch name read with `rev-parse --abbrev-ref`: 4 failures.
10. R6, a detached start not read: 2 failures.

## Deployment Plan

None.

## Related Issues/PRs

1. #2943: the Copilot finding this answers; it adds the dirty-tree check.
2. #2963: its fix, stacked on #2943, also changes `execute!`.

## Checklist

- [x] Policy fixes run before linter fixes
- [x] `execute!` returns to the start branch or commit, and reports when it cannot
- [x] A failed return exits 1
- [x] One mutant per change, each killed
