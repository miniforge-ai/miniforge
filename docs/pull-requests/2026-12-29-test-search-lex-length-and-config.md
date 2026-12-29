<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test(repo-index): pin the lexical search's length normalization and its config

## Overview

Three tests in `search_lex_test.clj` for parts of the lexical search that no test checked: that `search.edn` is
the config the search reads, that BM25 scores a shorter file higher by its length against the average, and that
the config's `:default-max-results` limits a search. No source changes.

## Motivation

Most of the existing search tests build an index of this repository and check the shape of the results: their
schema, their snippets, a relevant file near the top, an explicit `:max-results`, and scores in descending order.
The test #3647 adds ranks two small files. Without this change, repo-index's tests and context-pack's interface
test still pass when the average file length is a constant, when the result limit ignores the config, and when the
config file is missing; when every score is 0, only #3647's ranking test fails. Each of those is a mutant below,
and each fails one of the new tests.

## Changes in Detail

`components/repo-index/test/ai/miniforge/repo_index/search_lex_test.clj`:

1. Requires `ai.miniforge.repo-index.search-lex-config` as `lex-config`.
2. `test-the-search-config-comes-from-search-edn` (Layer 0): the loaded config holds the five keys of
   `config/repo-index/search.edn`.
3. `test-a-shorter-file-scores-higher-by-its-length-against-the-average` (Layer 1): `apple` once in a 2-token and
   a 6-token file, with a third file of 1 token, so the average length is 3. With `search.edn`'s k1 1.2 and b 0.75,
   the two scores are in the ratio 3.1 / 1.9, which cancels idf; a comment gives the arithmetic. The shorter file
   ranks first.
4. `test-the-config-s-max-results-limits-a-search` (Layer 1): three of four files match `apple`. With the config
   redefined to `{:default-max-results 2}`, the search returns two; with `search.edn`'s, three.
5. Both Layer 1 tests use `corpus`, the helper #3647 adds.

## Testing Plan

1. `search-lex-test` on the JVM, root `-M:dev:test`, with each test's time.
2. Mutants, in memory, each run with the source reloaded after it: against `search-lex-test` with this change, and
   against repo-index's seven test namespaces and context-pack's interface test without it:
   1. B4: the average file length is 1.0, in place of `compute-avg-doc-length`.
   2. B5: every file scores 0.0.
   3. B6: the result limit ignores the config and is always 10.
   4. B7: the config is read from a resource that does not exist.

### Results

On the JVM:

1. With this change, on #3647's head 26632ddf5d: `search-lex-test`, 12 tests, 51 assertions, no failure, no error.
2. Mutants against `search-lex-test` with this change, on 26632ddf5d:
   1. B4: one failure, in the length test.
   2. B5: four failures, in the length test and #3647's ranking test.
   3. B6: one failure, in the config limit test.
   4. B7: one failure, in the `search.edn` test.
   5. With the source restored, no failure.
3. Without this change, on #3647's earlier head 0eba48337a, whose repo-index and context-pack files are the same as
   26632ddf5d's: the eight namespaces pass, 79 tests and 11459 assertions. B4, B6 and B7 each change no
   assertion. B5 fails two, both in #3647's ranking test. With the source restored, no failure.
4. Times of the new tests: 0.1–2.1 ms each, over two runs of three.
5. clj-kondo, the cljfmt check and stratum-lint find nothing in the changed file.

## Deployment Plan

Test-only. Nothing needs setting.

## Related Issues/PRs

1. Stacked on #3647, which fixes `idf` and adds `corpus`, and which targets main now that #3645 has merged. This PR
   retargets main when #3647 merges.

## Checklist

1. [x] Each mutant fails a new test.
2. [x] No source changes.
3. [ ] Copilot review.
