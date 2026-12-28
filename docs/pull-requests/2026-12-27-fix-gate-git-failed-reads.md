<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# fix(gate): a git read that fails denies the lint, format and stale-references gates

**Branch:** `fix/gate-git-failed-reads`
**Base:** `main`

## Overview

The `:lint`, `:format` and `:stale-references` gates run through `git-change/failing-closed`, which denied when a git
read ended without exiting: at the deadline, at the capture limit, or on an interrupt. A read that could not start, or
that exited with an error, read as "no output", and the gate went on as if git had answered. Each read now says which
exits are answers. Any other ending is noted as a read that gave no answer, and the gate denies with its error marked
`:check/unfinished`.

## Motivation

A gate that cannot read the change has not checked it. Before this change, `git rev-parse` exiting 128 in a worktree
that is not a repository, or a listing that failed, gave the same result as an empty listing: the lint and format gates
skipped with a warning, and the stale-references gate passed. Some nonzero exits are answers, though: exit 1 from
`git rev-parse --verify --quiet` means no such commit, and exit 1 from `git grep` means no match. Those stay answers.

## Changes in Detail

1. `git-change-watch`:
   1. `ending` names how a call gave no answer: its outcome when it did not exit, `:not-started` when the executor
      threw, or `[:exited n]` for an exit outside the caller's answers.
   2. `noted` takes the caller's answer exits.
   3. `reason` names an exit ("exited 128") and a call that could not start.
2. `git-change`:
   1. `run` notes a call that exits outside its OK-EXITS, the exits it returns output for.
   2. `resolve-base` reads exit 1 as an answer: no such commit from `rev-parse --verify --quiet`, no merge base from
      `merge-base`. A range `A...B` checks that each side names a commit before it asks for the merge base, so a side
      that names none is an answer, not a failed `merge-base`.
   3. `regular-file-cat` exits 3 for a path that is not a regular file, and `file-text` reads exit 3 as that answer. A
      file that cannot be read exits as `cat` does and is noted.
   4. `unfinished-denial` sorts the endings by their text, since they are no longer all keywords.
3. `stale-references.repo`:
   1. `git` takes the caller's answer exits.
   2. `referencing-files` and `first-hit` read `git grep`'s exit 1 as no match.
   3. `before-content` asks `git ls-tree` whether the base holds a file at the path before `git show` reads it, so a
      new file is an answer.
   4. `check-stale-references`'s probe of the worktree (`rev-parse --git-dir`) denies when it fails.
4. `config/gate/messages/en-US.edn`: `:lint/git-unfinished`, `:format/git-unfinished` and
   `:stale-references/git-unfinished` say a command "did not finish or failed".

## Behavior changes

1. When a git read of the `:lint`, `:format` or `:stale-references` gate exits outside its answers or cannot start, the
   gate denies (`:lint-git-unfinished`, `:format-git-unfinished`, `:stale-references-git-unfinished`). Before, the lint
   and format gates skipped with a warning when git could not list the base, and denied with their own error type when
   git could not read the declaration or list the changed files; the stale-references gate passed.
2. A stale-references check in a worktree that is not a git repository denies. It passed with a warning before.
3. The `:syntax`, `:no-secrets` and policy-pack gates do not run under `failing-closed`, so a failed read there reads
   as before.

## Testing Plan

1. `git-answer-exits-test` (new, stubbed `subprocess/run-bounded`):
   1. `test-a-base-search-takes-exit-1-as-no-commit`: a ref that names no commit, a range with a side that names
      none and a range with no merge base each give way to the next candidate with no failed read, and only the range
      whose sides both resolve runs `merge-base`. Exit 128 is noted.
   2. `test-a-file-that-is-not-regular-is-an-answer`: exit 3 is nil with nothing noted; exit 1 is noted.
   3. `test-stale-references-reads-take-their-answers`: a file the base does not hold gives no content and runs no
      `git show`; one it holds gives its content; `git grep` exit 1 finds nothing with nothing noted, and exit 128 is
      noted.
2. `git-change-run-test/test-a-check-whose-call-did-not-exit-is-denied`: exit 0, and exit 1 where the caller reads it
   as an answer, keep the check's result; exit 128 and a call that could not start deny, marked unfinished, the reason
   named.
3. `git-unfinished-gates-test`: with every git call exiting 128, the lint, stale-references and format gates deny,
   marked unfinished.
4. `lint.check-test/test-a-git-failure-never-passes-as-no-declaration` and
   `format-test/test-a-link-check-that-fails-denies`: the failed listing, declaration read, changed-files listing and
   link check deny as `:lint-git-unfinished` and `:format-git-unfinished`.
5. The gate component's 45 test namespaces on the JVM, `*warn-on-reflection*` on: 424 tests, 1966 assertions, 2
   failures, 0 errors; under Babashka 439 tests, 2005 assertions, 2 failures, 1 error. The failures are
   `format-test/test-a-formatter-is-given-no-path-text-cannot-name`, whose file name APFS refuses on this machine; the
   error is a stack overflow under Babashka in `git-change-test`. Neither test changes here. The first commit's state
   gives the same failures and error.
6. The new and changed tests at their best warm pass of six on the JVM: 0 ms for those of `git-answer-exits-test`,
   `git-change-run-test` and `git-unfinished-gates-test`; 266 ms for
   `lint.check-test/test-a-git-failure-never-passes-as-no-declaration` and 494 ms for
   `format-test/test-a-link-check-that-fails-denies`, both older tests whose setup builds a git repository and does not
   change here.
7. Mutants, 10 of 10 killed.

## Size

313 reportable lines, under the 600-line budget, in two commits: 124 (the base search, the regular-file script and
the stale-references reads that tell a missing commit or file from a failed read) and 199 (a read that cannot start
or exits outside its answers is noted and denies). The second changes ten lines the first wrote.

## Deployment Plan

No migration. A run whose worktree git cannot read now stops at these three gates.

## Related Issues/PRs

Follows PR #3406, which gave the gates' git calls a deadline and made a read that does not finish deny these gates. A
later PR brings the `:syntax` and `:no-secrets` gates under `failing-closed`.

## Checklist

- [x] New assertions fail without the code under test (mutation check)
- [x] Stratum lint, clj-kondo, commit and PR budgets pass
- [ ] Copilot review comments answered
