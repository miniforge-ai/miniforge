<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(repo-index): the search index of a commit-source index reads the commit's blobs

## Overview

For an index built with `{:source :commit}`, `repo-index/build-search-index` now reads each file's
blob through one `git cat-file --batch` process (`scanner-git/read-blobs!`) and returns a search
index. Before, it returned an `:unsupported` anomaly. When git does not give every blob, it returns
an `:unavailable` anomaly. The search index of the default index, read from disk, is unchanged.
Nothing calls the commit source yet.

## Motivation

This is step 3 of the plan in #3643's Motivation. Governed packs switch to the commit source only
after the search index reads blobs too, so they lose no search results at any merged state:

1. #3643: the commit source, with search refused for it.
2. #3645: a move-only split of `search_lex.clj` into namespaces of three layers or fewer.
3. This PR: the search index reads blobs for a commit-source index.
4. The governed pack switch, after this PR has merged.

## Changes in Detail

1. `blob_content.clj` gets a third reducing function, `text`: a blob's whole text, decoded as UTF-8
   with U+FFFD for a malformed byte, as `slurp` reads the file on disk. It keeps every byte and
   decodes once at the end, so a character split across two reads decodes whole.
2. `search_lex_index.clj`:
   1. `doc-entry` (new, Layer 1) makes a document entry from a path and its text.
      `build-doc-entry` reads the file on disk and calls it. It moves from Layer 1 to Layer 2 because
      it now calls a Layer 1 function; this relabel is by hand, not by the autofix.
   2. `blob-doc-entries` (new, Layer 2) reads the blobs of the given files with one `read-blobs!`
      call and `text`, and gives their entries in order, or nil when `read-blobs!` gives nil.
   3. `read-file-content`'s docstring said it gives nil for a binary file. It does not: a binary
      file is read as UTF-8 text. The docstring now says so.
3. `search_lex.clj` `build-search-index` takes its documents from `blob-doc-entries` for an index
   with `:source :commit`, and from disk otherwise. It gives nil only when the commit source's
   blobs cannot be read.
4. `interface.clj` `build-search-index` returns that nil as an `:unavailable` anomaly, subtype
   `:anomalies.repo-index/search-commit-unreadable`, with catalog text. `anomaly/anomaly?` tells it
   from a search index with no documents. `build-index`'s docstring now says the search index reads
   the commit's blobs.
5. The catalog drops `:anomalies.repo-index/search-commit-unsupported`, which nothing uses after
   this change (no-dead-code), and adds `search-commit-unreadable`. Before removing it, a grep of
   every file in the repository found the key in four: `interface.clj`, `commit_source_test.clj`,
   the English catalog, and #3643's PR doc. That doc records #3643 and stays as it is. No other
   catalog has the key.
6. Which files the search index leaves out, from disk and from the blobs:
   1. Generated files (`:generated?`) are left out by both sources, before any read.
   2. On disk, a path that is not a regular file or that throws on read is left out. A
      commit-source index has no record for a link or a submodule (#3643's `commit-skip-reason`),
      and a file edited or deleted on disk is read from its blob, so the commit source has no such
      case.
   3. Neither source has a size limit or a binary check. A binary file is read as UTF-8 text by
      both. The disk source already holds every file's text in the search index, so the blob
      source holds no more than it does.
   4. A blob git cannot give fails the whole search index with the anomaly, where the disk source
      drops the one file. A commit-source index lists only blobs its scan read, so a missing blob
      means git failed. A search index that silently lacks a file would be worse than none.
7. The only git this adds is `read-blobs!`'s `cat-file --batch`, which already runs with
   `scanner-git/no-fetch-env`.

## Testing Plan

1. `commit_source_test.clj`, no git:
   1. For the 15 texts and chunk sizes 1, 3 and 8192 of the existing row, `text` gives what the
      search index's disk read (`read-file-content`) gives for the same bytes.
   2. Five malformed UTF-8 byte sequences, read one byte at a time, give what the disk read gives.
   3. With `read-blobs!` stubbed, a commit-source index's search index holds the stub's texts, and
      the generated file's blob is not asked for. An index whose only file is generated gives a search
      index with no documents, and no blob is asked for. A stub that gives nil gives the anomaly with
      its catalog text. An empty index read from disk still gives a search index with no documents.
2. `commit_source_integration_test.clj`, real git, in `projects/miniforge/test`:
   1. The commit index's search finds the committed text of a file edited on disk and of a file
      deleted on disk. The disk index's search finds neither.
   2. With every working-tree file deleted, the commit index's search index is unchanged.
   3. A record whose blob the repository lacks gives the anomaly.
   4. On a clean tree with a generated file, a binary file, a carriage return and a CRLF, the search
      index from disk equals the one from the commit, and neither holds the generated file.
3. Results, on main 215b2c97b7 with this change:
   1. repo-index's 8 test namespaces, context-pack's test namespace and the integration test: 96
      tests, 11944 assertions, no failure. The two commit-source namespaces: 17 tests, 401 assertions.
   2. The new and changed component tests take 0.4–26 ms. The new integration tests take
      423–579 ms and run git, so they are in `projects/miniforge`.
   3. Seven mutants, each run against the two commit-source namespaces, and each fails at least one
      test: the `:source` branch removed (12 failures), each chunk decoded on its own (3), `[]` in
      place of nil (6), generated files read (5), `:fault` in place of `:unavailable` (2), the text
      read from disk in place of the blob (5), and nil when there is no blob to read (2). With the
      source restored, 0 failures.
   4. On the changed source and test files, clj-kondo, stratum-lint and the cljfmt check find
      nothing. With `*warn-on-reflection*` on, the four changed source files compile with no
      reflection warning.

## Deployment Plan

No behavior change for the default index. Nothing calls the commit source.

The governed pack switch has one precondition. context-pack's `add-search-results` checks only for
nil, and `implement-context/build-context-pack` passes `build-search-index`'s result on as
`:search-index`. An anomaly passed there gives no search results and no error. The switch PR must
handle the anomaly before it passes a commit-source index.

## Related Issues/PRs

1. #3643 adds the commit source; #3645 splits `search_lex.clj`.
2. #3656 changes `search_lex_test.clj` only; this PR does not touch that file.
3. The governed pack switch follows this PR, with the precondition in the Deployment Plan.

## Checklist

1. [x] Apache header on the new file.
2. [x] User-facing text from the message catalog.
3. [x] Failures as data: an anomaly when git does not give every blob.
4. [x] Git tests under `projects/miniforge/test`.
5. [x] No new git call without `no-fetch-env`.
