<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(repo-index): an opt-in index read from the commit's blobs

## Overview

`repo-index/build-index` gets an opt-in source, `{:source :commit}`. With it, line counts and
`get-file` come from the blobs of HEAD's tree, read through one `git cat-file --batch` process, and
no working-tree file is opened. Nothing calls the new source yet. The default index is unchanged.
The interface stays API surface class 1 (internal domain boundary): in-process, EDN maps.

## Motivation

Governed context packs are built from the repo index, and the index reads the working tree. A
later PR builds governed packs from the commit source instead, so a pack holds the bytes of the
commit it names. This PR adds the source and nothing that uses it.

Governed mode is the default, so governed packs must not lose search results at any merged state.
The search index still reads files on disk. For a commit-source index, `build-search-index` returns
an anomaly. Governed packs switch to the commit source only after the search index reads blobs too:

1. This PR: the commit source, with search refused for it.
2. A move-only split of `search_lex.clj` into namespaces of three layers or fewer.
3. A PR on top of 2: the search index reads blobs for a commit-source index.
4. The governed pack switch, after 3 has merged.

## Changes in Detail

1. `repo_index/blob_content.clj` (new) holds two chunk reducing functions over one blob's bytes.
   Each has the arities `(rf)`, `(rf acc buf n)` and `(rf acc)`.
   1. `line-count` counts lines as `line-seq` does. That is how the scanner counts a file on disk:
      a line ends at a line feed, a carriage return, or both together, and a last line with no
      end counts. It keeps no bytes.
   2. `first-lines` gives what `get-file` reads from disk: `{:content :lines :truncated?}` for the
      first N lines. It keeps the bytes up to the Nth line feed. Past that it looks only for a line
      that is not empty, which makes the read truncated, and returns `reduced` there.
2. `repo_index/scanner_git.clj`:
   1. `start-batch` starts `git cat-file --batch`. git starts from the same environment as the
      scanner's other git commands: the process environment without the repository variables,
      with `--no-replace-objects`. Both now go through `git-builder`. Error output is dropped.
   2. `read-blobs!` asks for each id in turn and reduces its bytes with the given function. It
      gives the results in order. It gives nil when an id names no blob, the bytes do not match
      the size in the header, no line feed follows them, git does not start, or the pipe fails.
      It also gives nil when the thread is interrupted, and the interrupt flag stays set. The loop checks the
      flag before it checks for the end of the ids, so an interrupt during the last blob's read gives nil too.
      A function that returns `reduced` stops taking bytes, and the rest of the blob is read and dropped, so
      the next header lines up.
   3. On every exit, including a throw from the reducing function, the `finally` destroys the
      process, then `reap!` waits for it and joins the watcher, on the calling thread, within 11 s for both.
      An interrupt pending on entry, or one that arrives during a wait, does not end the reap: the wait
      resumes, and the flag is set again at the end. The reap throws nothing, so the loop's value or the
      reducing function's throw reaches the caller.
   4. A read from a process pipe does not see `Thread.interrupt`. `watch!` starts a daemon thread
      that destroys the process once the reading thread is interrupted. It checks every 50 ms and
      ends when the read ends.
   5. Every git of the commit source runs with `GIT_NO_LAZY_FETCH=1` (`no-fetch-env`, git 2.45 or
      later). In a partial clone, a blob the clone lacks is then missing, git fetches nothing,
      and the index is nil. Git older than 2.45 ignores the variable and can still fetch a blob
      the clone lacks, as the default scan's git can today.
   6. `parse-ls-tree-line` also reads a submodule's record (type `commit`, size `-`) and gives
      `:mode` and `:type`. It reads a blob only with a size in digits and a commit only with
      `-`, and gives nil for anything else.
   7. The default scan calls `blob-entries`, not `tree-entries`. `blob-entries` keeps only the
      blob records, which are the records main's parser read, so the default scan lists what it
      listed before, odd records included.
   8. `tree-entries` is for the commit source. It keeps submodules and gives nil when any record
      does not parse, such as the `BAD` size a partial clone prints for a blob it lacks.
   9. `tree-sha` takes an optional extra environment. Both of its forms call `run-git-command` with
      `tree-sha-args`; neither calls the other through the var, so a test that redefines
      `tree-sha` with one argument, as main's `scanner_git_env_integration_test` does, still wraps
      the real call.
3. `repo_index/scanner.clj`:
   1. `scan-commit` builds the index from `tree-entries` and `read-blobs!` with `line-count`. The
      index records `:source :commit`.
   2. `commit-skip-reason` decides from the tree alone. `:outside-tree` as before, `:submodule`
      for a submodule's commit, which has no blob, and `:symlink` for mode 120000, whose blob is
      the name of the link's target.
   3. `file-record` builds the record for both scans. The default scan's records are unchanged.
4. `repo_index/interface.clj`:
   1. `build-index` takes an optional `{:source :commit}`.
   2. `get-file` reads the blob for a commit-source index (`read-blob-limited`, with
      `first-lines`). It still returns nil for a path the index does not list.
   3. For a commit-source index, `build-search-index` returns an `:unsupported` anomaly with the
      subtype `:anomalies.repo-index/search-commit-unsupported` and catalog text.
      `anomaly/anomaly?` tells it apart from a search index with no documents. The search index
      holds whole files read from disk today, and this PR does not change that.
5. `repo_index/schema.clj`: `:submodule` joins the skip reasons, and `:source` is optional with
   the one value `:commit`.
6. `repo-index/deps.edn` adds `anomaly`. Every project with repo-index, and the `bb miniforge`
   task, already has it.
7. The repo-index message catalog has the anomaly's text.

### Known gap: no deadline

The batch has no time limit. Today's scanner git commands have none either. A git that stops
answering blocks the caller until the caller's thread is interrupted. A follow-up PR gives the
scanner's git commands a deadline, for both sources.

## Testing Plan

1. `components/repo-index/test/.../commit_source_test.clj` runs no git:
   1. For 15 texts, cut into 1-, 3- and 8192-byte chunks, `line-count` equals the scanner's count
      on disk (`count-lines`). The texts have line feeds, lone carriage returns, both together,
      empty lines, a multi-byte character, and none.
   2. For the same texts and caps 0, 1, 2, 3 and 500, `first-lines` equals `get-file`'s disk read
      (`read-file-limited`).
   3. The capped read returns `reduced` at the first line past the cap.
   4. The batch header: the size for the asked id, and nil for `missing`, another id, another
      type, no line feed, or a line past the cap.
   5. A tree record parses only as a blob with a size in digits or a submodule with `-`. A
      blob with `-` or `BAD` and a submodule with digits give nil, as main's parser gave.
   6. The commit scan's skip reasons for a link, a submodule, a path outside the tree, and a file.
   7. For an empty index read from disk, `build-search-index` gives a search index with no
      documents. For the same index with `:source :commit`, it gives the anomaly, with its type,
      subtype and catalog text.
2. `projects/miniforge/test/.../commit_source_integration_test.clj` runs real git in temp
   repositories. The fixture commit has `src/a.clj`, `src/b.clj`, `docs/c.md` (all three line
   ends), a link, and a submodule entry. After the commit, `src/a.clj` is edited and `src/b.clj`
   deleted.
   1. The default index gives the disk's counts and contents, skips the link, and lists no
      submodule. These are the values main's scanner gives for the same repository.
   2. The commit index gives the commit's counts and skips the link and the submodule. `get-file`
      reads the commit's bytes, including the deleted file. After every working-tree file is
      deleted, the index and `get-file` are the same.
   3. A 1 MB blob, larger than a pipe buffer, reads whole on one thread. Two requests for it give
      the same count twice. Capped at its first line, which reduces after the first line feed, it is
      read to its end before the next blob, whose read is right too.
   4. A missing id between two present ones gives nil, and the process and its watcher are gone.
      A tree with a blob the repository lacks gives no index.
   5. Early exits, each checking that the process and its watcher are gone:
      1. A fake batch whose bytes are not followed by a line feed gives nil.
      2. A fake batch that prints a header for more bytes than it writes, then exits, gives nil.
      3. A git that does not start gives nil.
      4. A reducing function that throws: the throw reaches the caller. One that throws an
         IOException gives nil, as a pipe that fails does.
      5. A fake batch that answers nothing, and an interrupt: nil within 5 s, flag still set.
      6. A reducing function whose completion sets the interrupt flag: nil, flag still set. With no
         interrupt, the same id gives its count.
   6. A blob-less partial clone over `file://` gives no index. A direct `read-blobs!` gives nil,
      and the blob is still absent after both. The test is skipped on git older than 2.45.
   7. `watch!` replaced by a thread that interrupts the reading thread once the reap waits on it.
      After a missing id: nil, the flag set again, and no throw. After a reducing function throws:
      its throw, with the flag set again.
3. One-off checks in the test job, not kept as tests:
   1. main's `scanner.clj` and `scanner_git.clj`, loaded under another namespace, and the new
      default scan, run on this repository's worktree.
   2. The commit index against the default index on the same worktree. Line counts may differ
      only for files changed since HEAD.
   3. main's `parse-ls-tree-line` beside the new parser with `blob-entries`' blob filter, on 12
      records: a blob, a link, a path with a line feed, `BAD`, a blob with `-`, a submodule with
      `-` and with digits, a tree, no tab, a short id, no path, and an empty record. A bb run of
      this check gave the same result for all 12.
4. Mutants, applied in memory and each run against the two new test namespaces:
   1. `get-file` reads the disk for a commit-source index.
   2. `scan-commit` counts lines on disk.
   3. Links kept.
   4. Submodules kept.
   5. A missing blob read as empty.
   6. No destroy in the `finally`, which leaves the process running after a failed read.
   7. No `GIT_NO_LAZY_FETCH`.
   8. The watcher ignores an interrupt.
   9. The reap without holding the interrupt flag, run on the reap before `reap!`.
   10. A carriage return is not a line end.
   11. The truncated read drops trailing empty lines.
   12. `build-search-index` builds a search index for a commit-source index.
   13. A git that does not start throws.
   14. Any pairing of record type and size parses.
   15. `read-blob!` recurs on a read of -1, which a blob that ends before its header's size gives.
       The runner gives each mutant 60 s and counts one still running then as killed by timeout.
   16. The end of the ids checked before the interrupt flag.
   17. `holding-interrupt` around the two waits in place of `reap!`, so an interrupt during a wait throws.
   18. `read-blob!` gives its result at the first `reduced`, without reading the rest of the blob.
   19. No `catch IOException` in `read-blobs!`, so an IOException from the reducing function propagates.
5. The existing repo-index and context-pack tests and the project's repo-index tests run
   unchanged.

### Results

On main 7d81a24c64 with this PR's changes, in one JVM, with git 2.48.1:

1. repo-index's seven test namespaces, context-pack's `interface_test`, and the project's
   `commit_source_integration_test` and `scanner_git_env_integration_test`, 10 namespaces: 92 tests, 11779
   assertions, no failure. The two new namespaces: 12 tests, 321 assertions.
2. In three runs, the new component tests take 0.0–23 ms each. The new integration tests take 196–732 ms and
   spawn git, so they are in `projects/miniforge`. The partial-clone test ran; it was not skipped.
3. The one-off checks:
   1. main's scanner and the new default scan on this worktree: 8855 files each, none skipped, the same index.
   2. The commit index on the same worktree: 8855 files, the same paths, one submodule skipped. Line counts
      differ for 6 files, all of them files this PR changes since HEAD.
   3. The 12 records: main's parser and the new one with `blob-entries`' filter give the same result for each.
4. Mutants 1–14 each fail tests: 1, 3 failures; 2, 2; 3, 3; 4, 7; 5, 4; 6, 3; 7, 3; 8, 3; 9, 1; 10, 7; 11, 9;
   12, 4; 13, 1; 14, 1. With the source restored, 0 failures.
5. The first run of item 1 found an error in main's `scanner_git_env_integration_test`: its one-argument redef of
   `tree-sha` received two arguments, because `tree-sha`'s one-argument form called its two-argument form through
   the var. Changes item 2.9 is the fix; main's test is unchanged.
6. For each of the four commits, on main's files in a scratch repository: clj-kondo, stratum-lint and the cljfmt
   check find nothing. The pre-commit hook passed on each and counted 117, 158, 179 and 165 reportable lines.
   `bb pr-budget` counted 597.
7. A second run, after the review changes, on the same base: the two new namespaces, 12 tests, 324 assertions,
   no failure, and the partial-clone test ran. The component tests take 0.0–33 ms, the integration tests
   179–671 ms. Mutant 15 was still running at the 60 s deadline, so it is killed by timeout: under it, the new
   row's read returns -1 forever. On the three changed source and test files, clj-kondo, stratum-lint and the
   cljfmt check find nothing.
8. A third run, after the second review, on the same base: the 10 namespaces of item 1, 93 tests, 11795
   assertions, no failure; the two new namespaces, 13 tests, 331 assertions. The partial-clone test ran. The
   reap test takes 193–199 ms and spawns git, so it is in `projects/miniforge`. Mutants 16 and 17 each fail one
   test; with the source restored, 0 failures. On the changed source and test files, clj-kondo, stratum-lint and
   the cljfmt check find nothing. With `*warn-on-reflection*` on, the five changed source files compile with no
   reflection warning; before the `long` around `reap!`'s join timeout and the `Process` hint on `read-blobs!`'s
   process, `scanner_git.clj` had four.
9. A fourth run, after the third review, on the same base: the two new namespaces, 14 tests, 336 assertions, no
   failure. The drain test takes 259–268 ms and the early-exit test 843–911 ms; both spawn git, in
   `projects/miniforge`. Mutants 18 and 19 each fail one test, and each passes the tests before this review. With
   the source restored, 0 failures. On the changed source and test files, clj-kondo, stratum-lint and the cljfmt
   check find nothing.

## Deployment Plan

No behavior change. Nothing calls `{:source :commit}`. The default index, `get-file` and the search
index are unchanged for it.

## Size

MINIFORGE_PR_BUDGET_OVERRIDE: three reviews asked for tests, a reap helper and docstring lines; the PR is 684 lines.

The PR was 597 reportable lines before the reviews. The first review's changes add 8: the new test row and the
`try+` require, and docstring lines for the API class, `no-fetch-env` and `blob-entries`. The second review's
changes add 60: `reap!` and `reap-ms`, the loop's new order, the test rows for an interrupt during the last read
and during the reap, and the reap test's two helpers. The third review's changes add 19: the drain test, the
IOException row, and `read-blobs!`'s docstring, which now says an IOException from the reducing function gives nil.

## Related Issues/PRs

1. #3365 builds the governed context pack check that the later switch moves to the commit source.
2. The `search_lex.clj` split, the search-from-blobs PR and the governed pack switch follow, in the
   order the Motivation gives.

## Checklist

1. [x] Apache header on the new files.
2. [x] User-facing text from the message catalog.
3. [x] Failures as data: nil for a scan or read git cannot complete, an anomaly for search.
4. [x] Git tests under `projects/miniforge/test`.
5. [x] stratum-lint, kondo, tests and mutants on the committed head.
