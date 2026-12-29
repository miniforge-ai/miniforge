<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(phase-software-factory): a governed implement's context pack is read from the commit's blobs

## Overview

A governed implement now builds its context pack from a repo index with `{:source :commit}`. Line
counts, file contents and search documents come from the blobs of HEAD's tree in the host
placeholder worktree, not from its files on disk. The check that the pack matches the capsule
compares the capsule's `git hash-object --no-filters` ids with the blob ids the index lists, and
reads no host file. When a governed implement uses no pack, its warning names the cause as a
keyword; when the capsule's files differ from the blobs, it names up to 10 of them and their count.
A local implement still builds its pack from its worktree; when it cannot build one, it now logs
a warning naming the cause.

## Motivation

This is step 4 of the plan in #3643's Motivation:

1. #3643: the commit source, with search refused for it.
2. #3645: a move-only split of `search_lex.clj` into namespaces of three layers or fewer.
3. #3663: the search index reads blobs for a commit-source index.
4. This PR: governed packs switch to the commit source.

This PR comes after #3663, merged as bb3a6a55da, so a governed pack never goes without its search
index.

Before this PR, a governed pack's contents were read from the host worktree's files at scan time,
and `pack-matches-capsule?` hashed those files again when it ran. Nothing tied the bytes the pack
held to the bytes it hashed. Now the pack is read from the commit's blobs and the check compares
the capsule with those blobs' ids, so the pack and the check use the same bytes.

## Changes in Detail

1. `implement_context.clj` `build-context-pack` takes a third argument, the index options for
   `repo-index/build-index`: `{:source :commit}` for a governed run and nil for a local run.
   1. With no pack it returns an `:unavailable` anomaly, subtype
      `:anomalies.phase/context-pack-unbuilt`, with catalog text and the cause as `:implement/cause`:
      `:scan-failed` when the scan gives no index, `:search-index-failed` when the search index is an
      anomaly, and `:pack-build-failed` when a step throws. Before, a failed scan or a step that
      threw gave nil, and a search-index anomaly was passed on to `build-pack`.
   2. Its catch is the repo's `try+` pattern: an Error or an interrupt propagates. Before, `catch
      Exception` also took an interrupt as no pack. A commit scan or search index cancelled while
      it reads blobs returns nil with the thread's interrupt flag set and throws nothing
      (`scanner-git/read-blobs!`), so after the build `build-context-pack` checks the flag and, when
      it is set, propagates the interrupt (`cleanup/propagate!`), as `capsule-git` and `host-git`
      do. This holds in both modes and for a built pack too.
   3. The inner catch around `build-search-index` is gone. A search index that throws now gives no
      pack (`:pack-build-failed`); before, it gave a pack with no search results. This holds in
      both modes, since both build the same pack.
2. `pack-differences` (Layer 1) replaces `pack-matches-capsule?`. It runs the capsule's
   `hash-object --no-filters` over the pack's files and compares each id with that path's
   `:blob-sha` in the pack's index. It gives [] when all match or the pack holds no file, and the
   differing paths in pack order otherwise; a path the index does not list differs. It gives nil
   when the capsule's git fails or prints another number of ids than there are paths. No host git
   runs.
3. `no-pack-cause` (Layer 0) names why a governed implement has no pack: `:no-common-commit` (the
   checkouts are not both clean at one commit, or a probe could not say), the cause the anomaly
   carries, `:capsule-hash-failed`, `:files-differ`, or `:checkout-changed` (a checkout changed while
   the pack was built). `no-pack-warning` (Layer 1) builds the warning's data from it, and
   `differing-paths-shown` (10) caps the paths it names.
4. `implement.clj` `build-implement-task` passes the index options, uses a governed pack only when
   `pack-differences` gives [] and `pack-at-capsule-commit?` holds, and returns the cause and the
   differences. `enter-implement`'s `:implement/context-from-capsule` warning takes its data from
   `no-pack-warning`; it is logged once each time the source changes to the capsule.
   1. For a local run whose pack cannot be built, `build-implement-task` also returns the anomaly,
      and `enter-implement` logs `:implement/context-pack-unbuilt` with the anomaly's catalog text
      and `:implement/cause`. It logs on every round whose build fails, since each round builds the
      pack again. Before, a local run with no pack logged nothing.
5. The catalog:
   1. `:implement/context-from-capsule` said no pack "from the host worktree" matched. A governed
      pack is no longer read from the host worktree's files, so it now says no context pack is used
      for the capsule's checkout, with the cause.
   2. `:implement/context-differs` (new) names the differing files and their count.
   3. `:implement/context-pack-unbuilt` (new) is the anomaly's text.
6. Docstrings that said the pack reads the host's files now say what it reads: `context-source`,
   `pack-at-capsule-commit?` and `resolve-existing-files`. The comment in `implement-probes.edn`
   no longer lists `hash-object` among the host's probes.
7. `context-source`, `host-head` and `pack-at-capsule-commit?` are otherwise unchanged. No existing
   stratum label moved. The stratum autofix placed two new forms, `no-pack-warning` and the test
   `test-a-pack-that-cannot-be-built-is-an-anomaly-naming-its-cause`, at Layer 1, where their calls
   put them.

## Known Limits

1. The pack's search results reach no prompt, in either mode. `build-implement-task` takes the
   repository map from the pack, and in a local run its files; nothing reads `:search-results`
   except `pack-paths`. In a governed run they add files to the capsule check. From #321 to #3486
   the pack rode on the task as `:task/context-pack`, where it was kept for later rounds; no prompt
   code read its search results. This PR does not change that.
2. The map's line counts for files the pack does not hold are not compared with the capsule. For a
   file the capsule's checkout filters change (an LFS pointer, an eol conversion), the map gives the
   blob's count. A follow-up can mark map entries whose attributes set a filter.
3. The host worktree must still be clean at the capsule's commit (`host-head`), though a governed
   pack no longer reads its files. Dropping that check is a follow-up PR.
4. A capsule file whose checkout attributes change its bytes on disk (an eol conversion such as
   `eol=crlf`, `ident`, a `working-tree-encoding`) never has its blob's id under `--no-filters`. So
   a pack holding such a file gives `:files-differ`, and the run has no pack. Before, a host
   checkout with the same attributes wrote the same bytes and matched. A check with git showed it
   for `eol=crlf` and `ident`: after a fresh checkout, status reads clean and each file's
   `hash-object --no-filters` id differs from its blob's, while a plain `text` file's matches.

## Testing Plan

1. Component tests, `implement_context_source_test.clj`, with a fake capsule and a stub of the host's
   git:
   1. Capsule ids that are the index's blob ids: no differences, and no host git runs.
   2. A capsule id that differs: the pack is not used, the cause is `:files-differ`, and the warning
      names the file and the count.
   3. A pack file the index does not list differs; a capsule that prints fewer ids than paths gives
      no answer.
   4. A capsule whose `hash-object` fails: no pack, cause `:capsule-hash-failed`.
   5. A pack that could not be built: the cause its anomaly names.
   6. 12 differing files: the warning names 10 and counts 12.
   7. `build-context-pack`: `:search-index-failed`, `:scan-failed` and `:pack-build-failed`, the
      options passed to `build-index`, and an Error that propagates. A scan, or a search index,
      that sets the thread's flag and throws nothing: the interrupt propagates and the flag stays
      set. With the flag clear, a scan that gives no index is still `:scan-failed`.
   8. A governed run passes `{:source :commit}`, a local run nil; a checkout that changes while the
      pack is built gives `:checkout-changed`; the first warning gives `:no-common-commit`.
   9. A local run whose pack cannot be built: one `:implement/context-pack-unbuilt` warning per
      round, with the catalog's text and `:scan-failed`, and no capsule warning.
2. Real git, `projects/miniforge/test/.../implement_context_source_integration_test.clj`:
   1. A host whose own config smudges `src/a.clj` on checkout, so its file differs from the blob
      while status reads clean. A pack read with `{:source :commit}` holds the blob's text and one
      read from disk the host's; the governed run, with the capsule holding the blob's bytes, uses
      the pack.
   2. The capsule's file changed while its status reads clean: the differing path is `src/a.clj`.
3. Mutants, each run against both context-source namespaces:
   1. No `{:source :commit}` for a governed run.
   2. `pack-differences` compares with a host `hash-object`, as before.
   3. A path the index does not list matches.
   4. A search-index anomaly is passed on to `build-pack`.
   5. No cap on the paths named.
   6. Ids are paired with paths when their counts differ.
   7. `enter-implement` logs no warning for a local pack that cannot be built.
   8. `build-context-pack` does not check the thread's flag.
   9. `build-context-pack` always propagates an interrupt, flag set or not.
4. The phase-software-factory component tests, the workflow run 7 regression test, and the DAG
   task-scope and lint-redirect integration tests, unchanged.

### Results

Run on the JVM on the changed tree, before the commits:

1. The phase-software-factory component tests (44 namespaces) and the four other namespaces above: 456
   tests, 2455 assertions, 0 failures, 0 errors.
2. The two context-source namespaces: 30 tests, 200 assertions, 0 failures.
3. In the host filter row, status read the smudged file clean, as the row needs.
4. All nine mutants fail the tests, with the number of failing assertions:
   1. No `{:source :commit}`: 1, in the component test's index-options row. The integration test
      does not catch it, since a pack read from disk still lists the same blob ids.
   2. The host `hash-object` comparison: 15, in six tests, the host filter row included.
   3. An unlisted path that matches: 1.
   4. The search-index anomaly passed on: 3.
   5. No cap: 3.
   6. Ids paired when the counts differ: 1.
   7. No local warning for a pack that cannot be built: 3, all in the local row.
   8. No check of the thread's flag: 2, the scan and search-index rows.
   9. An interrupt always propagated: 7, the flag-clear row among them.
   After the source was restored, 0 failures.
5. Times, best of three: each new or changed component test 0.1–1.0 ms, and the test with the local
   warning row 3.0–5.3 ms in three runs; the host filter integration test 830 ms, which is why it is under
   `projects/miniforge/test`.
6. clj-kondo 0 errors and 0 warnings, cljfmt clean, stratum-lint with no rewrite after the two
   placements above, markdownlint clean.
7. After merging main at bb3a6a55da, which holds #3663, on the merged tree: the same 48 namespaces,
   456 tests, 2455 assertions, 0 failures, 0 errors; the two context-source namespaces 30 tests and
   200 assertions; each of the seven mutants fails the tests with the same counts as above. The
   merge's diff against this branch equals #3663's head against the new main, its diff against main
   equals this branch against #3663's head, and its remerge diff is empty.
8. With the check of the thread's flag, on the merged tree: the 48 namespaces, 456 tests, 2458
   assertions, 0 failures, 0 errors; the two context-source namespaces 30 tests and 203
   assertions; mutants 8 and 9 as above, and the first seven with the same counts.

## Deployment Plan

Main, with #3663 merged as bb3a6a55da, is merged into this branch. Behavior changes:

1. A governed implement's map, file contents and search documents come from the commit's blobs.
2. The no-pack warning has new text and carries `:implement/cause`, and for `:files-differ` the
   paths and count.
3. In both modes, a search index that throws gives no pack instead of a pack without search
   results, and an interrupt during the pack build propagates instead of giving no pack, whether
   it was thrown or left as the thread's flag.
4. A local implement whose pack cannot be built logs `:implement/context-pack-unbuilt`, naming the
   cause, on each such round. Before, it logged nothing.
5. A governed pack holding a file whose checkout attributes convert it on disk gives `:files-differ`
   and no pack (Known Limits, item 4). Before, it matched a host checkout with the same attributes.

## Related Issues/PRs

1. #3643, #3645 and #3663 are steps 1 to 3 of the plan.
2. #3365 added the governed pack check that this PR moves to the blob ids.
3. Follow-ups: drop `host-head`'s clean check; mark map entries whose attributes set a filter.

## Checklist

1. [x] User-facing text from the message catalog.
2. [x] Failures as data: `build-context-pack` returns an anomaly naming its cause.
3. [x] Real-git tests under `projects/miniforge/test`.
4. [x] stratum-lint, kondo, cljfmt, tests and mutants, on the tree these commits hold.
