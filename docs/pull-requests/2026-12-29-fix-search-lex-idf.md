<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(repo-index): the lexical search's idf uses BM25's N − df + 0.5

## Overview

The lexical search's `idf` computed ln(1 + (N − df − 0.5)/(df + 0.5)). BM25's is ln(1 + (N − df + 0.5)/(df + 0.5)).
With −0.5, a term found in every indexed file had a negative idf, so each occurrence lowered a file's score: for
files `x y` and `x x` and the query `x`, `x y` ranked first. `idf` now adds 0.5, as BM25 does, and is above 0 for
every df up to N. This fixes code already on main; #3645 moved it unchanged.

## Motivation

Copilot's review of #3645 found the case above. For a term in every file, the old idf was ln(1 − 0.5/(N + 0.5)):
−0.223 for two files, −0.154 for three, −0.005 for a hundred. For a term in fewer files it was positive but
smaller than BM25's: 0.182 against 0.470 for two of three files.

## Changes in Detail

1. `search_lex_score.clj`: `idf` adds 0.5 to N − df in place of subtracting it. Its docstring states the formula
   and that the value is above 0 for every df up to N.
2. New `search_lex_score_test.clj`: `test-idf-is-bm25-s-and-above-zero-for-a-term-in-every-document` pins idf for
   a term in 2 of 3 documents, ln 1.6, and in 3 of 3, ln(8/7), which must be above 0.
3. `search_lex_test.clj`:
   1. A `corpus` helper builds a search index over files written to a temporary directory, deleted once the index
      holds their text.
   2. `test-a-term-in-every-file-ranks-the-file-with-more-of-it-first`: Copilot's case. For files `x y` and `x x`
      and the query `x`, `x x` ranks first, with the higher score.

## Testing Plan

1. repo-index's test namespaces and context-pack's `interface_test`, the one other component whose tests read
   search results, on the JVM.
2. Main's formula as a mutant: both new tests must fail under it.
3. Callers: `git grep` for `search-lex` and `build-search-index` outside repo-index finds context-pack's builder
   and implement's context. context-pack's `dedup` keeps the highest `:score` per file and sorts by it; nothing
   compares a score with a threshold, and the `SearchHit` schema's `:score` is any double.

### Results

On #3645's head 2ab1d85fe0 with this change, in one JVM:

1. repo-index's seven test namespaces and context-pack's `interface_test`: 79 tests, 11457 assertions, no failure.
   The existing search tests, which rank files of this repository, pass unchanged.
2. Under main's formula both new tests fail, 4 assertions in all. With the source restored, 0 failures.
3. The new tests take 0.0–0.2 ms and 1.1–3.0 ms.
4. At a babashka REPL, main's formula gives −0.154 for N 3 and df 3, −0.223 for N 2 and df 2, and 0.182 for N 3
   and df 2; BM25's gives 0.134 and 0.470 for the first and last.
5. clj-kondo, the cljfmt check and stratum-lint find nothing in the three changed Clojure files.

## Deployment Plan

Every query's scores change. The order changes only where the query's terms have different document frequencies,
which changes their relative weight, or where a term is in every indexed file, whose sign flips. Nothing needs
setting.

## Related Issues/PRs

1. #3645, merged as 7bdc9ae5ba, moved this code to `search-lex-score`. This PR was stacked on it and now targets
   main, which is merged into this branch.
2. Copilot's thread on #3645 that found the case.

## Checklist

1. [x] `idf` matches BM25's formula, and its docstring states it.
2. [x] Both new tests fail under main's formula.
3. [x] No caller compares a score with a threshold.
4. [ ] Copilot review.
