<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(repo-index): drop the index cache; build-index returns its scan

## Overview

`build-index` ran the full scan and only then looked the tree up in its
cache. A cache hit therefore saved no work. It replaced the fresh scan with
an older index of the same HEAD tree, possibly from another checkout. The
cache is removed: `build-index` returns the scan. The storage namespace,
its tests, and every write under the repository go with it.

## Motivation

The post-merge review of #2586 found that a shared-cache hit reuses
working-tree line counts. `scanner/count-lines` reads each file from the
checkout, and the index stores the counts in `:files` and `:total-lines`.
A worktree with uncommitted edits at the same HEAD filled the cache for a clean sibling.
The sibling then showed the wrong counts in its repo map.

On a hit, #2586 already rebound `:repo-root`. Rebinding the line counts
as well would leave nothing from the cache that the fresh scan lacks. So
the cache had no remaining use.

## Changes in Detail

1. `interface/build-index` is `(scanner/scan repo-root)`.
2. `storage.clj` and `storage_test.clj` are removed. Nothing else read or
   wrote the cache.
3. The new `build_index_test.clj` covers two real worktrees at one HEAD.
   One has an edited file; each index reports its own line counts. It also
   checks that nothing is written under `.git/miniforge` or `.miniforge`.

## Testing Plan

1. `build-index-test`, `interface-test`, `search-lex-test` and
   `repo-map-test` under the shared JVM lock: 30 tests, 0 failures.
2. Run against main's cached `build-index`, the new test fails on both
   the line count and the cache directory.

## Deployment Plan

None. Caches already written are no longer read and can be deleted:
`<repo>/.git/miniforge/index/` (written since #2586) and
`<repo>/.miniforge/index/` (written before it).

## Related Issues/PRs

Follows #2586 (post-merge review). Refs #2378.

## Checklist

- [x] build-index returns the fresh scan
- [x] Cache code and its tests removed
- [x] Two-worktree regression test
