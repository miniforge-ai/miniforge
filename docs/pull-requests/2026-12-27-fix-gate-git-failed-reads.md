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

1. `git-change-runner/in-capsule` reads an executor result with no exit code, an executor's error, as a call that
   did not start (`:not-started`).
2. `git-change-watch`:
   1. `ending` names how a call gave no answer: its outcome when it did not exit, `:not-started` when the executor
      threw, or `[:exited n]` for an exit outside the caller's answers.
   2. `noted` takes the caller's answer exits.
   3. `reason` names an exit ("exited 128") and a call that could not start.
3. `git-change`:
   1. `run` notes a call that exits outside its OK-EXITS, the exits it returns output for.
   2. `answer-argv` runs a read under `sh`, which exits as the read does, except that the read's exit 1 is given as 3
      and its own 3 as 2. `answer-exits`, 0 and 3, are the answers of a read run this way, so a bare exit 1 is not an
      answer, whatever gave it.
   3. `resolve-base` runs its reads by `answer-argv` and takes git's exit 1 as an answer: no such commit from
      `rev-parse --verify --quiet`, no merge base from `merge-base`. A range `A...B` checks that each side names a
      commit before it asks for the merge base, so a side that names none is an answer, not a failed `merge-base`. A
      read that gives no answer ends the search with no base.
   4. `regular-file-cat` exits 3 for a path that is not a regular file, and `file-text` reads exit 3 as that answer. A
      file that cannot be read exits as `cat` does and is noted.
   5. `unfinished-denial` sorts the endings by their text, since they are no longer all keywords.
   6. `relative-path?` is a non-blank path that is not absolute and has no `..` segment, for a read that passes the
      name as one argument and lists names NUL-delimited. `checkout-relative-path?`, which the capsule reads use, is
      that and no line break, as before.
4. `stale-references.repo`:
   1. `git` takes the caller's answer exits and runs by `git-change/answer-argv`.
   2. `referencing-files` and `first-hit` read `git grep`'s exit 1, given as 3, as no match.
   3. `before-content` asks `git ls-tree` whether the base holds a file at the path before `git show` reads it, so a
      new file is an answer. A path that is not `git-change/relative-path?` (absolute, blank, or with a `..`
      segment) is no file, with no git run; a name holding a carriage return or a line feed is read, since
      `ls-tree -z` lists names NUL-delimited. Git prints the name with empty and `.` segments dropped, so a listed blob
      counts only when its printed name is the path so spelled (`./src/a.clj` names `src/a.clj`; the children
      listed for `src/` are not that file), and its content is read by the printed name.
   4. `check-stale-references`'s probe of the worktree (`rev-parse --git-dir`) denies when it fails. The branch that
      passed with a warning after a failed probe is removed: `failing-closed` replaces that result with its denial.
5. `config/gate/messages/en-US.edn`: `:lint/git-unfinished`, `:format/git-unfinished` and
   `:stale-references/git-unfinished` say a command "did not finish or failed". `:stale-references/git-unavailable`,
   the removed branch's warning, is removed.

## Behavior changes

1. When a git read of the `:lint`, `:format` or `:stale-references` gate exits outside its answers or cannot start, the
   gate denies (`:lint-git-unfinished`, `:format-git-unfinished`, `:stale-references-git-unfinished`). Before, the lint
   and format gates skipped with a warning when git could not list the base, and denied with their own error type when
   git could not read the declaration or list the changed files; the stale-references gate passed.
2. A stale-references check in a worktree that is not a git repository denies. It passed with a warning before.
3. In a governed run, a lint or format git read whose executor result has no exit code denies, as a read that could
   not start.
4. A base read or a stale-references search that comes back with exit 1 denies; git's own exit 1 comes back as 3. A
   base read that gives no answer ends the search, so no later candidate becomes the base.
5. The `:syntax`, `:no-secrets` and policy-pack gates share the base search. When it gives no base under item 4, the
   syntax and no-secrets gates deny as unable to read the checkout, and the policy-pack gate judges each changed file
   whole.
6. The `:lint` gate's export of the base tree and its base listing of each file (`lint.base`) are reads of item 1.
   When one exits outside its answers, the gate gives the unfinished denial, with only the errors whose reads
   completed, such as a finding on a file the base lacks. It does not report the linter's own error, and it does not
   report that the linter cannot run here (`:lint/cannot-run`), which needs every base read to have returned.

## Testing Plan

1. `git-answer-exits-test` (new, stubbed `subprocess/run-bounded`):
   1. `test-answer-argv-gives-exit-1-as-3` runs `sh`: exits 0, 1, 3 and 128 come back as 0, 3, 2 and 128, and
      arguments with a space, an empty one and a `$` reach the command as given.
   2. `test-a-base-search-takes-exit-1-as-no-commit`: a ref that names no commit, a range with a side that names
      none and a range with no merge base each give way to the next candidate with no failed read, and only the range
      whose sides both resolve runs `merge-base`. Exit 128 or a bare exit 1 on the first candidate gives no base, is
      noted, and the next candidate is not read.
   3. `test-a-file-that-is-not-regular-is-an-answer`: exit 3 is nil with nothing noted; exit 1 is noted.
   4. `test-stale-references-reads-take-their-answers`: a file the base does not hold gives no content and runs no
      `git show`; one it holds gives its content; `./src/a.clj` and `src//a.clj` give the content `git show` reads
      as `base:src/a.clj`; an absolute path, a path with a `..` segment and a blank path give nil, with nothing noted
      and no git run; `src/` gives nil though git lists `src/a.clj` for it; `src/producer\r.clj` and
      `src/producer\n.clj` give the content `git show` reads by those names; `git grep`'s exit 1 finds nothing with
      nothing noted, and exit 128 or a bare exit 1 is noted.
   5. `test-only-a-nul-listed-read-takes-a-line-break`: a name holding a carriage return or a line feed is
      `relative-path?` and not `checkout-relative-path?`; an absolute path, a `..` path and a blank path are neither.
2. `git-change-run-test/test-a-check-whose-call-did-not-exit-is-denied`: exit 0, and exit 1 where the caller reads it
   as an answer, keep the check's result; exit 128 and a call that could not start deny, marked unfinished, the reason
   named.
3. `git-unfinished-gates-test`: with every git call exiting 128, the lint, stale-references and format gates deny,
   marked unfinished. `test-an-executor-error-or-a-bare-exit-1-denies`: an executor's error with no exit code denies
   lint and format, the read named as not started; an executor answering exit 1 denies them too, and so does every
   host read exiting 1 for stale-references, whose reads run on the host.
4. `stale-references-test/test-a-worktree-that-is-not-a-git-repository-denies`: the gate as registered, on a
   directory that is not a git repository, denies with `:stale-references-git-unfinished`. It replaces the
   `check-guards` row that called the check directly and read the removed warning.
5. `gate.git-change-integration-test` (projects/miniforge/test, real git):
   `test-a-base-read-of-a-dot-slash-path-gives-the-file`: `src/a.clj` and `./src/a.clj` give the base's content, and
   `src/` gives none. `test-a-removed-def-in-a-producer-named-with-a-line-break-denies` (new): a change that removes a
   def from `src/producer\r.clj`, which an importer calls, is denied with that def as its error.
6. `git-failed-read-test/test-a-base-read-that-exits-outside-its-answers-is-not-a-linter-that-cannot-run`, the
   `:lint` gate as registered with a linter run that names none of its files and fails the same way at the base: with
   every read done, the linter cannot run here; with one base listing exiting 128, or the base export exiting 1, the
   unfinished error alone.
7. `lint.check-test/test-a-git-failure-never-passes-as-no-declaration` and
   `format-test/test-a-link-check-that-fails-denies`: the failed listing, declaration read, changed-files listing and
   link check deny as `:lint-git-unfinished` and `:format-git-unfinished`.
8. The gate component's 44 test namespaces on the JVM, `*warn-on-reflection*` on: 456 tests, 2113 assertions, 2
   failures, 0 errors. Under Babashka, with `gate.git-change-integration-test` as well: 459 tests, 2118 assertions, 2
   failures, 1 error. Neither result is this PR's, and neither test changes here:
   1. The 2 failures are the two rows of `format-test/test-a-formatter-is-given-no-path-text-cannot-name`, which fail
      the same way on this macOS host on main at e6e3eab235: the file named with byte 0xff reads back empty.
   2. The error is Babashka's alone: its native image refuses to construct a `StackOverflowError` in
      `git-change-test/test-a-capsule-read-passes-on-an-interrupt-or-error-an-exec-carries`. On the JVM that test
      passes.

   The 13 test namespaces of the miniforge project and phase-software-factory that run these gates,
   `gate.git-change-integration-test` among them, on the JVM: 75 tests, 283 assertions, 0 failures, 0 errors. No
   reflection warning names a file this PR changes.
9. The new and changed tests at their best warm pass of six on the JVM: 48 ms for
   `git-answer-exits-test/test-answer-argv-gives-exit-1-as-3`, which runs sh; 292 ms for the new project test
   `git-change-integration-test/test-a-base-read-of-a-dot-slash-path-gives-the-file`; 27 ms for
   `stale-references-test/test-a-worktree-that-is-not-a-git-repository-denies`; 0 ms for the rest of
   `git-answer-exits-test`, `git-change-run-test`, `git-failed-read-test` and `git-unfinished-gates-test`. Three older
   tests whose setup builds a git repository change here without new setup: 261 ms for
   `stale-references-test/check-guards`, which loses one row, 266 ms for
   `lint.check-test/test-a-git-failure-never-passes-as-no-declaration` and 494 ms for
   `format-test/test-a-link-check-that-fails-denies`. The line-break tests were timed in a later run on a loaded
   machine: 0 ms for `git-answer-exits-test/test-only-a-nul-listed-read-takes-a-line-break` and for the changed
   `git-answer-exits-test/test-stale-references-reads-take-their-answers`, and 4501 ms for the new project test
   `git-change-integration-test/test-a-removed-def-in-a-producer-named-with-a-line-break-denies`, which builds a
   repository. The dot-slash project test above took 3652 ms in that run.
10. Mutants: 29 of 30 killed. The survivor reads the probe's exit 128 as an answer; the gate still denies, because
    the reads that then run fail and are noted. The four for the line-break fix: `before-content` back on
    `checkout-relative-path?`, failing the project test and the stubbed reads; `relative-path?` refusing a line break;
    `checkout-relative-path?` taking one.

## Size

563 reportable lines from the merge base with main, under the 600-line budget, in seven commits and merges of main:
124 (the base search, the regular-file script and the stale-references reads that tell a missing commit or file from a
failed read), 199 (a read that cannot start or exits outside its answers is noted and denies), 21 (the stale-references
branch the second commit left unreachable is removed), 128 (a capsule result with no exit code did not start, and base
reads and stale-references searches no longer take a bare exit 1 as an answer), 48 (a stale-references base read names
the file as git prints it), 21 (the `:lint` gate's base reads that exit outside their answers, after the merge) and 108
(a base read takes a file whose name holds a line break). In the seventh, the commit hook's stratum lint moved
`checkout-relative-path?` to layer 1 and `capsule-file-head` and `capsule-file-bytes` to layer 2, and the count takes
each moved line as removed and added. The merges add no lines to the count. The second commit changes ten lines the
first wrote, the fourth changes lines the first and second wrote, the fifth changes lines the first and fourth wrote,
and the seventh changes lines the fifth wrote.

## Deployment Plan

No migration. A run whose worktree git cannot read now stops at these three gates.

## Related Issues/PRs

Follows PR #3406, which gave the gates' git calls a deadline and made a read that does not finish deny these gates.
Main is merged in, with PR #3593: its `:lint` comparison with the base reads the base by an export and a listing,
the reads behavior change 6 covers.

## Checklist

- [x] New assertions fail without the code under test (mutation check)
- [x] Stratum lint, clj-kondo, commit and PR budgets pass
- [ ] Copilot review comments answered
