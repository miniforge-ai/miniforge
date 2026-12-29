<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# fix(gate): a git read that fails denies the syntax and secrets gates

**Branch:** `fix/gate-syntax-secrets-failed-reads`
**Base:** `fix/gate-git-failed-reads`

## Overview

The `:syntax` and `:no-secrets` gates, as registered, now run through `git-change/failing-closed`, as `:lint`,
`:format` and `:stale-references` do. A git read that gives no answer denies the gate with an error marked
`:check/unfinished`, and the errors that completed reads found are kept. Stacked on `fix/gate-git-failed-reads`
(#3619), whose `relative-path?` this PR uses, and merges after it.

## Motivation

A gate that cannot read the change has not checked it. The syntax and secrets gates gave a failed read its own error
(`:worktree-uninspectable`, `:file-unreadable`) and showed it to the implementer as something to fix. A failed read is
not the implementer's to fix: marked `:check/unfinished`, the phase keeps the gate's failure and leaves it out of the
implementer's prompt.

## Changes in Detail

1. `syntax`:
   1. The registered `:check` is `(git-change/failing-closed check-syntax :syntax-git-unfinished
      :syntax/git-unfinished)`.
   2. A changed file whose read fails, and a checkout whose changes cannot be listed, give errors marked
      `:check/from-failed-read`, which `checked` replaces with its unfinished denial. A file named with no content, and
      every syntax error a completed read found, stay.
2. `no-secrets` and `policy`:
   1. `policy` registers `:no-secrets` as `(git-change/failing-closed no-secrets/check-no-secrets
      :no-secrets-git-unfinished :no-secrets/git-unfinished)`.
   2. `check-no-secrets` marks its `:worktree-uninspectable` error `:check/from-failed-read`. A finding still beats
      unreadability: the gate denies with the unfinished error and every finding.
   3. The scratch index's removal runs through `git-change/cleanup!`, under its own bound and outside the watch, so a
      removal that fails is logged and does not change the verdict.
   4. `gate/outgoing-secrets`, which the persist step calls before a commit or push, calls `check-no-secrets`
      directly, as before: a read that fails there gives `:worktree-uninspectable`, which holds the push.
3. `git-change`:
   1. `base-text` lists the path with `git ls-tree -z` before it reads it, and reads only a blob listed under the path
      itself. A path the base does not hold, or holds a tree at, is an answer: nil, with nothing noted. The path must
      be `relative-path?`.
4. `config/gate/messages/en-US.edn`: `:syntax/git-unfinished` and `:no-secrets/git-unfinished`.

## Behavior changes

1. A syntax or secrets gate whose git read fails denies with `:syntax-git-unfinished` or `:no-secrets-git-unfinished`,
   marked `:check/unfinished`, in place of `:worktree-uninspectable` or `:file-unreadable`.
2. A file the change adds no longer reaches `git cat-file` for its base text.
3. With #3619's file read, a changed file that links to a file that is not there, or whose lookup passes through a
   directory the reader cannot search, denies the syntax gate as unfinished. A changed file shown not to be a regular
   file, such as a link to a directory or a FIFO, still gives `:file-unreadable`. The secrets gate does not use this
   read.

## Testing Plan

1. `syntax-secrets-failed-read-test` (new, stubbed `subprocess/run-bounded`):
   1. `test-a-base-text-lists-the-path-before-it-reads-it`: a path the base does not hold, or holds a tree at, gives
      nil with nothing noted and no blob read; a blob listed under the path gives its text; a listing that exits 128
      gives nil and is noted.
   2. `test-syntax-denies-when-a-git-read-gives-no-answer`: with every read done the gate passes, or a changed file
      that does not read gives its syntax error. Git exiting 128, or the changes' listing stopping at its deadline,
      denies with the error marked unfinished. With `src/b.clj`'s read stopped at its deadline and `src/a.clj` not
      reading, the gate gives the unfinished error and `a.clj`'s syntax error, not `b.clj`'s unreadable one.
   3. `test-no-secrets-and-the-syntax-capability-deny-a-failed-read`: git exiting 128 denies the no-secrets gate,
      marked unfinished, and the syntax capability's violation says why.
2. `gate.no-secrets-failed-read-integration-test/test-each-failed-read-denies-on-both-paths` (new,
   projects/miniforge/test, real git): with every read done, or with the scratch index's removal exiting 128, the gate
   and `gate/outgoing-secrets` both pass. With each of ten reads exiting 128 in turn (the base search, the snapshot's
   git dir, index path, index copy, add and tree, the commit listing, the change listings, the blob read and the blob
   diff), the gate denies as unfinished and `outgoing-secrets` as uninspectable.
3. `gate.git-change-integration-test/test-a-changed-file-that-links-to-no-file-denies-syntax-as-unfinished` (new,
   projects/miniforge/test, real git): a changed file that links to a file that is not there denies the syntax gate
   with `:syntax-git-unfinished`, marked unfinished, on the host and through a capsule's exec.
4. Changed tests:
   1. `no-secrets-test`: a worktree git cannot read, and a history blob read that exits 128, give
      `:no-secrets-git-unfinished` (`test-a-history-read-that-fails-denies-as-unfinished`, renamed from
      `unreadable-history-is-uninspectable-test`). A secret found while another part cannot be read gives the
      unfinished error, then the finding.
   2. `syntax-test`: a worktree git cannot read gives `:syntax-git-unfinished`. The row for a changed file that
      cannot be read links it to a directory, in place of a file that is not there, and still gives `:file-unreadable`
      at its path.
   3. `git-unfinished-gates-test`: the stand-in lists the config file NUL-delimited, as a blob under its own name.
   4. `git-change-interrupt-integration-test`: on an interrupted thread the no-secrets gate denies with
      `:no-secrets-git-unfinished`, marked unfinished.
5. Babashka, the gate component's 45 test namespaces with `gate.git-change-integration-test`,
   `gate.git-change-interrupt-integration-test` and `gate.no-secrets-failed-read-integration-test`: 473 tests, 2191
   assertions, 2 failures, 1 error. These are the results #3619 reports, from tests this PR does not change: the two
   rows of `format-test/test-a-formatter-is-given-no-path-text-cannot-name` on this macOS host, and Babashka's refusal
   to construct a `StackOverflowError` in `git-change-test`.
6. The JVM, `*warn-on-reflection*` on: the gate component's 45 test namespaces, 459 tests, 2124 assertions, 2
   failures (the same two format-test rows), 0 errors; the 14 test namespaces of the miniforge project and
   phase-software-factory that run these gates, `gate.no-secrets-failed-read-integration-test` among them: 80 tests,
   327 assertions, 0 failures, 0 errors. No reflection warning names a line this PR changes.
7. `test-a-git-held-by-a-fifo-config-ends-at-the-deadline` and `test-lint-and-stale-references-deny-on-a-fifo-config`
   passed three times each under Babashka, on this branch and on its base.
8. Times, warm best of three under Babashka: 0 to 1 ms for each new unit test. The renamed
   `test-a-history-read-that-fails-denies-as-unfinished` takes 309 ms, as it did before this PR (308 ms); like the
   other tests in `no-secrets-test`, it builds a repository. The new
   `test-a-changed-file-that-links-to-no-file-denies-syntax-as-unfinished` takes 262 ms, in projects/miniforge/test.
   `syntax-test/what-cannot-be-read-fails-the-gate-test`, one row of which this PR changes, takes 391 ms, as it did
   before the change (428 ms).
9. Mutants: 14 of 14 killed. The syntax and no-secrets gates registered without `failing-closed`; a failed file read,
   the syntax gate's uninspectable error and the no-secrets gate's uninspectable error each not marked
   `:check/from-failed-read`; the scratch index removed under the watch; a failed snapshot read not uninspectable on
   the direct path; `base-text` reading without the listing, and reading a tree. With `fix/gate-git-failed-reads`
   merged in: `file-text` taking exit 4 as an answer, a path whose stat succeeds exiting 4, and a link that does not
   resolve exiting 3, each killed by the syntax rows; the syntax gate registered without `failing-closed`, killed by
   the new project test.

## Size

223 reportable lines from the merge base with `fix/gate-git-failed-reads`, under the 600-line budget, in three commits
and two merges: 156 (the syntax and secrets gates run through `failing-closed`, and `base-text` lists the path first),
50 (the project test of each failed read on both secrets paths) and 17 (the syntax rows for the file read merged in).
The merges add no lines to the count.

## Deployment Plan

No migration. A run whose checkout git cannot read stops at the syntax and secrets gates, as it already did at the
lint, format and stale-references gates.

## Related Issues/PRs

Follows #3619 (`fix/gate-git-failed-reads`), which made a git read that gives no answer deny the lint, format and
stale-references gates, and merges after it.

## Checklist

- [x] New assertions fail without the code under test (mutation check)
- [x] Stratum lint, clj-kondo, commit and PR budgets pass
- [ ] Copilot review comments answered
