<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# fix(gate): a git read that fails denies the syntax and secrets gates

**Branch:** `fix/gate-syntax-secrets-failed-reads`
**Base:** `main`

## Overview

The `:syntax` and `:no-secrets` gates, as registered, now run through `git-change/failing-closed`, as `:lint`,
`:format` and `:stale-references` do. A git read that gives no answer denies the gate with an error marked
`:check/unfinished`, and the errors that completed reads found are kept. It uses `relative-path?` from #3619
(`fix/gate-git-failed-reads`), which is merged.

## Motivation

A gate that cannot read the change has not checked it. The syntax and secrets gates gave a failed read its own error
(`:worktree-uninspectable`, `:file-unreadable`) and showed it to the implementer as something to fix. A failed read is
not the implementer's to fix: marked `:check/unfinished`, the phase keeps the gate's failure and leaves it out of the
implementer's prompt.

## Changes in Detail

1. `syntax`:
   1. The registered `:check` is `(git-change/failing-closed check-syntax :syntax-git-unfinished
      :syntax/git-unfinished)`.
   2. A changed file whose read fails (`git-change/file-read`'s `:failed?`), and a checkout whose changes cannot be
      listed, give errors marked `:check/from-failed-read`, which `checked` replaces with its unfinished denial. A
      changed file shown not to be a regular file, a file named with no content, and every syntax error a completed
      read found, stay.
2. `no-secrets` and `policy`:
   1. `policy` registers `:no-secrets` as `(git-change/failing-closed no-secrets/check-no-secrets
      :no-secrets-git-unfinished :no-secrets/git-unfinished)`.
   2. `check-no-secrets` marks its `:worktree-uninspectable` error `:check/from-failed-read`. A finding still beats
      unreadability: the gate denies with the unfinished error and every finding of a version measured against its
      base (item 2.6).
   3. The scratch index's removal runs through `git-change/cleanup!`, under its own bound and outside the watch, so a
      removal that fails is logged and does not change the verdict.
   4. `gate/outgoing-secrets`, which the persist step calls before a commit or push, calls `check-no-secrets`
      directly, as before: a read that fails there gives `:worktree-uninspectable`, which holds the push.
   5. `git-change/version-diff`, the host-side diff of the artifact's own version of a file against its base, runs
      under the check's watch (`watch-only`) with the context's `:execution/git-env`, so a diff that gives no answer
      is noted and the gate denies as unfinished.
   6. `check-no-secrets` searches for the base (`git-change/base-or-head`), and reads each artifact version's base and
      diff, each under a watch of its own (`git-change-watch/watched-within`, new), whose endings also reach the check's
      watch. A version whose base listing, base blob read or diff gave no answer, and every version when the base search
      gave none, was measured against nothing, so its findings may be text the base already holds: they go in a
      `:secrets-detected` error marked `:check/from-failed-read`, which `checked` leaves out beside its unfinished
      denial. The findings of every other version, a new file's included, stay. With no watch, as from
      `gate/outgoing-secrets`, nothing is marked.
3. `git-change`:
   1. `base-text` lists the path with `git ls-tree -z` before it reads it, and reads only a blob listed under the
      path's `listed-name`, by the name git printed. A path the base does not hold, or holds a tree at, is an answer:
      nil, with nothing noted. The path must be `relative-path?`.
   2. `listed-name` (new): a path as `git ls-tree` prints a name, with its empty and `.` segments dropped, so
      `./src/a.clj`, `src//a.clj` and `src/./a.clj` are each `src/a.clj`. `stale_references/repo.clj`'s
      `before-content` uses it in place of its own copy of that rule.
   3. `file-read` (new): `{:text :failed?}` for a checkout file. A path shown not to be a regular file
      (`regular-file-cat`'s exit 3) is an answer, `:failed?` false; a read that fails is `:failed?` true, and noted.
      `file-text` returns its `:text`.
4. `config/gate/messages/en-US.edn`: `:syntax/git-unfinished` and `:no-secrets/git-unfinished`.

## Behavior changes

1. A syntax or secrets gate whose git read fails denies with `:syntax-git-unfinished` or `:no-secrets-git-unfinished`,
   marked `:check/unfinished`, in place of `:worktree-uninspectable` or `:file-unreadable`.
2. A file the change adds no longer reaches `git cat-file` for its base text.
3. With #3619's file read, a changed file that links to a file that is not there, or whose lookup passes through a
   directory the reader cannot search, denies the syntax gate as unfinished. A changed file shown not to be a regular
   file, such as a link to a directory or a FIFO, still gives `:file-unreadable`, also when another changed file's
   read fails. The secrets gate does not use this read.
4. An artifact file named with empty or `.` segments, such as `src//a.clj`, is measured against its base blob, as
   `src/a.clj` and `./src/a.clj` are.
5. A search for the base, a diff of the artifact's own version, or a listing or read of its base blob, that gives no
   answer denies the secrets gate as unfinished. That version's findings, and every version's after a failed base
   search, are left out of the result: measured against nothing, they can
   name a secret-shaped line its base already holds, which is not the implementer's to remove. The findings of every
   other version stay beside the unfinished error, and a later round whose reads complete reports that version's
   findings. `gate/outgoing-secrets` reads no artifact, and its result does not change.
6. A local run whose checkout is a directory that is not a git repository is still denied at implement. With no base
   ref named, the secrets gate has denied there since #2238 (`:worktree-uninspectable`), the syntax gate since #2693
   (`:worktree-uninspectable`) and the stale-references gate since #3619 (`:stale-references-git-unfinished`). From
   this PR the syntax and secrets gates deny there as unfinished: a gate in a directory git cannot read has read
   nothing.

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
   4. `test-a-part-of-a-watched-check-has-its-own-endings`: a part whose read exits 128 gives that ending, which the
      check's watch also holds; a part whose reads answer, after the check's own read exited 128, gives none; with no
      watch, a part gives none.
2. `gate.no-secrets-failed-read-integration-test/test-each-failed-read-denies-on-both-paths` (new,
   projects/miniforge/test, real git): with every read done, or with the scratch index's removal exiting 128, the gate
   and `gate/outgoing-secrets` both pass. With each of ten reads exiting 128 in turn (the base search, the snapshot's
   git dir, index path, index copy, add and tree, the commit listing, the change listings, the blob read and the blob
   diff), the gate denies as unfinished and `outgoing-secrets` as uninspectable.
3. `gate.git-change-integration-test/test-a-changed-file-that-links-to-no-file-denies-syntax-as-unfinished` (new,
   projects/miniforge/test, real git): a changed file that links to a file that is not there denies the syntax gate
   with `:syntax-git-unfinished`, marked unfinished, on the host and through a capsule's exec.
4. Five more project tests (new, projects/miniforge/test, real git), each on the host and through a capsule's exec:
   1. `gate.git-change-integration-test/test-a-path-spelled-with-dot-or-empty-segments-reads-its-base-blob`:
      `base-text` reads `src/a.py` as `src/a.py`, `./src/a.py`, `src//a.py` and `src/./a.py`, and the secrets gate
      passes an artifact that names that unchanged, secret-shaped file by each spelling.
   2. `gate.no-secrets-failed-read-integration-test/test-a-failed-artifact-diff-denies-as-unfinished`: with the
      artifact's version diffed, the gate passes; with that diff exiting 128 or timing out, it denies as unfinished.
   3. `gate.git-change-integration-test/test-a-completed-read-s-error-is-kept-when-another-read-fails`: a changed file
      that links to a directory beside one that links to a file that is not there gives the unfinished error and the
      directory link's `:file-unreadable`.
   4. `gate.no-secrets-failed-read-integration-test/test-a-version-measured-against-no-base-shows-no-finding`: a version
      that keeps its base's secret-shaped line and adds a plain one passes. With the base search, its base listing, its
      blob read or its diff exiting 128 or timing out, the gate gives the unfinished error alone; the check itself,
      watched, denies with that finding marked `:check/from-failed-read`, and the watch holds the ending.
   5. `gate.no-secrets-failed-read-integration-test/test-only-a-version-measured-against-no-base-loses-its-findings`:
      with `a.py`'s base listing exiting 128 or timing out, a secret added to `b.py`, whose reads complete, gives the
      unfinished error and `b.py`'s finding; a new file holding a secret gives its finding, also beside `a.py`'s
      failed listing. `gate/outgoing-secrets` finds a secret in the worktree, unmarked, with every read done and with
      the commit listing exiting 128.
5. Changed tests:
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
6. Babashka, with main at 8d5c43c173 merged in: the gate component's 46 test namespaces with
   `gate.git-change-integration-test`, `gate.git-change-interrupt-integration-test` and
   `gate.no-secrets-failed-read-integration-test`: 485 tests, 2320 assertions, 6 failures, 1 error, from tests this
   PR does not change. Two are the rows of `format-test/test-a-formatter-is-given-no-path-text-cannot-name` and one
   is Babashka's refusal to construct a `StackOverflowError` in `git-change-test`, as #3619 reports. Four are the rows
   of `lint.path-check-test/test-a-linter-is-given-no-path-text-cannot-name`, from #3549, which check the same
   `src/<0xff>.clj` file as the format rows; under Babashka they fail the same way on main's own gate sources. All
   six read that file back empty on this macOS host.
7. The JVM, `*warn-on-reflection*` on, with main merged in: the gate component's 46 test namespaces, 466 tests, 2172
   assertions, 6 failures (the same two format-test rows and four path-check rows), 0 errors; the 14 test namespaces
   of the miniforge project and phase-software-factory that run these gates,
   `gate.no-secrets-failed-read-integration-test` among them: 85 tests, 408 assertions, 0 failures, 0 errors. No
   reflection warning names a line this PR changes.
8. `test-a-git-held-by-a-fifo-config-ends-at-the-deadline` and `test-lint-and-stale-references-deny-on-a-fifo-config`
   passed three times each under Babashka, on this branch and on its base.
9. Times, warm best of three under Babashka: 0 to 1 ms for each new unit test. The renamed
   `test-a-history-read-that-fails-denies-as-unfinished` takes 309 ms, as it did before this PR (308 ms); like the
   other tests in `no-secrets-test`, it builds a repository. The new
   `test-a-changed-file-that-links-to-no-file-denies-syntax-as-unfinished` takes 262 ms, in projects/miniforge/test.
   `syntax-test/what-cannot-be-read-fails-the-gate-test`, one row of which this PR changes, takes 391 ms, as it did
   before the change (428 ms). The five project tests in item 4 take 2222 ms, 1422 ms, 337 ms, 5427 ms and 3763 ms,
   in projects/miniforge/test.
10. Mutants: 33 of 33 killed. The syntax and no-secrets gates registered without `failing-closed`; a failed file
    read, the syntax gate's uninspectable error and the no-secrets gate's uninspectable error each not marked
    `:check/from-failed-read`; the scratch index removed under the watch; a failed snapshot read not uninspectable on
    the direct path; `base-text` reading without the listing, and reading a tree. With `fix/gate-git-failed-reads`
    merged in: `file-text` taking exit 4 as an answer, a path whose stat succeeds exiting 4, and a link that does not
    resolve exiting 3, each killed by the syntax rows; the syntax gate registered without `failing-closed`, killed by
    the new project test. Then, each killed by its project test in item 4: `base-text` comparing the path as given,
    `base-text` reading the blob by the path as given, and `before-content` keeping the path as given; the
    artifact-version diff run without the watch; every file that does not read marked failed, `file-read` calling
    every read that gives no text failed, and a failed read left unmarked. Then, each killed by the new rows: a part's
    endings kept from the check's watch (killed by the unit test and by the project test), an unwatched part watched
    anyway, a part given the whole watch's endings (killed by the unit test and by the mixed row), a version never
    marked, every version marked, the marked findings' error left unmarked, a marked version's findings counted with
    the rest, the marked findings left out of the check's own result, and the completed versions' findings dropped when
    another version's read failed. Then, each killed by the base-search row: the base search's endings not passed to
    the versions, and the base searched outside a watch of its own; and every version marked as after a failed base
    search, killed by the mixed row.

## Size

514 reportable lines from the merge base with main, under the 600-line budget, in eight commits that change code and
four merges: 156 (the syntax and secrets gates run through `failing-closed`, and `base-text` lists the path first), 50
(the project test of each failed read on both secrets paths), 17 (the syntax rows for the file read merged in), 52 (a
base blob named with `.` or empty segments is read), 37 (a failed diff of an artifact's version denies the secrets
gate), 66 (syntax keeps a completed read's unreadable error beside a failed one), 166 (the secrets gate shows no finding
of a version measured against no base) and 20 (a version measured after a failed base search is marked). The later
commits rewrite lines the first one added, so the total is less than the sum. The merges add no lines to the count.

## Deployment Plan

No migration. A run whose checkout git cannot read stops at the syntax and secrets gates, as it already did at the
lint, format and stale-references gates.

## Related Issues/PRs

Follows #3619 (`fix/gate-git-failed-reads`, merged), which made a git read that gives no answer deny the lint, format
and stale-references gates.

## Checklist

- [x] New assertions fail without the code under test (mutation check)
- [x] Stratum lint, clj-kondo, commit and PR budgets pass
- [ ] Copilot review comments answered
