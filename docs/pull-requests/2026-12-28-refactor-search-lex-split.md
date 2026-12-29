<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(repo-index): split search_lex.clj into namespaces of three layers or fewer

## Overview

`repo_index/search_lex.clj` had eight layers, so stratum-lint's SL003 refused any commit that
edited it. This PR moves its functions into three new namespaces and leaves `search-lex` with
three layers. Nothing else changes: each function body moves unchanged, the public API of
`search-lex` is unchanged, and no test changes.

## Motivation

A later PR makes the search index read blobs for an index built from the commit's blobs
(`repo-index` `{:source :commit}`, added in the commit-source PR). That PR edits the search
index's construction, and SL003 blocks it while the file has eight layers. Moving the functions
apart first keeps that later change small.

## Changes in Detail

1. `search_lex_index.clj` (new): `tokenize`, `read-file-content`, `build-inverted-index`,
   `compute-avg-doc-length` and `build-doc-entry`. Two layers.
2. `search_lex_config.clj` (new): `config-path`, `load-search-config` and the `search-config`
   delay. Three layers.
3. `search_lex_score.clj` (new): `idf`, `bm25-k1`, `bm25-b`, `bm25-term-score` and
   `score-document`. Three layers.
4. `search_lex.clj` keeps `build-search-index` and `search`, their public names unchanged, plus
   `extract-snippet`, `find-matching-lines`, `collect-candidates`, the three `default-*` accessors,
   `score-and-rank` and `build-snippets`. Three layers. The rich comment block is unchanged.
5. The only edits besides the moves:
   1. Each stratum label is the one stratum-lint gives in the new file.
   2. A function another namespace now calls is public: `tokenize`, `build-inverted-index`,
      `compute-avg-doc-length`, `build-doc-entry`, `score-document` and `search-config`.
   3. A call into a moved function is qualified with the new alias (`lex-index/`, `lex-score/`
      or `lex-config/`).
   4. The `search-lex` docstring names the three new namespaces.
6. `interface.clj` still calls `search-lex/build-search-index` and `search-lex/search`, and is
   not changed.
7. The first commit adds the three namespaces as copies, and nothing calls them in that commit.
   The second removes the originals from `search_lex.clj` and points the calls at the copies.
   The move is two commits because it is over the 200-line commit limit. Any commit that edits
   `search_lex.clj` must leave it at three layers or fewer, so the removal is one commit. The PR
   is squash-merged, so main never holds the copies unused.

## Testing Plan

1. A script compares the top-level forms of main's `search_lex.clj` with those of the four
   files. Before comparing, it removes from both sides the `^{:stratum n}` labels, `defn-` (read
   as `defn`), `^:private`, and the alias prefixes `lex-index/`, `lex-score/` and `lex-config/`.
   Result, against main at 7d81a24c64, after its cljfmt reformat: main has 23 forms and the four
   files have 23. Each of main's forms appears exactly once, none is extra, and all 23 are equal
   after the removal. The comparison does not ignore whitespace: the split was made from main's
   formatted file, and cljfmt changes no line of the four files. The rich comment block and the
   four license headers are byte-equal to main's.
2. The repo-index and context-pack test namespaces run unchanged on the head. The repo-index
   tests also run on the first commit's tree, where the three new namespaces must load.
3. One-off checks in the test job, not kept as tests:
   1. main's `search_lex.clj`, loaded under another namespace, against the split on this
      repository's worktree. The search index is compared, and so are the results of six
      queries with default and explicit options.
   2. `search-config` equals the `search.edn` resource, so the resource still loads from the
      new namespace. No test can see this, because the resource's values equal the code's
      defaults.
4. Mutants, applied in memory and each run against `search-lex-test` and `build-index-test`.
   Each one replaces one call into a moved function:
   1. The query is not tokenized.
   2. No document entries.
   3. No inverted index.
   4. A fixed average document length.
   5. No score.
   6. `default-max-results` ignores the config.

   Mutants 4, 5 and 6 survive. main's tests do not pin a score or the average document length,
   and no test sets a `max-results` in the config that differs from the code's default (the same
   gap as check 3.2). So this PR's test run does not show that the scores are right. Checks 1 and
   3.1 show that the moved code and its results are unchanged. A separate test PR adds the
   assertions that kill all three; this PR stays a move.

### Results

On main 7d81a24c64 with the split, before it was committed, in one JVM with git 2.48.1:

1. repo-index's six test namespaces and context-pack's `interface_test`, 7 namespaces: 77 tests,
   11446 assertions, no failure.
2. Check 3.1: the same search index, with 8854 documents. Each of the 12 query and option pairs
   gives the same results as main: 10 hits with the default options, 3 with `:max-results 3`, and
   none for a query that matches no document.
3. Check 3.2: `search-config` equals the `search.edn` resource.
4. Mutants 1, 2 and 3 give 5, 7 and 7 failures. Mutants 4, 5 and 6 survive, as item 4 of the Testing
   Plan explains. With the source restored, 0 failures.
5. The first commit's tree, e24b3358ca, in its own JVM: the three new namespaces load, and repo-index's
   six test namespaces give 66 tests, 11423 assertions, no failure.

## Deployment Plan

No behavior change. The split moves code only.

## Related Issues/PRs

1. The commit-source PR adds `{:source :commit}`, and a search index for it is refused there.
2. The search-from-blobs PR comes next, on top of this one.

## Checklist

1. [x] Apache header on the new files.
2. [x] Moves only, checked form by form against main.
3. [x] No test changed.
4. [x] stratum-lint, kondo, tests and mutants on the code the head commits.
