<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(mcp-context-server): save the persistent cache atomically

## Overview

`save-cache!` now writes `.miniforge/context-cache.edn` to a sibling temp file
and renames it into place.

## Motivation

The cache is shared across phases through the worktree. A bare `spit` that is
interrupted, or that races a concurrent phase server, leaves truncated EDN.
`read-cache-edn` then returns nil and the next phase silently loses its
pre-populated context.

## Changes in detail

1. `write-edn-atomically!` writes the EDN to a uniquely named `.tmp` file
   beside the cache file.
2. It moves the temp file over the cache file with `ATOMIC_MOVE` and
   `REPLACE_EXISTING`.
3. It deletes the temp file when the write or the move fails.
4. `save-cache!` still logs a failed save and does not throw.

## Testing plan

`context_cache_test.clj` adds two tests:

1. `save-cache-leaves-no-temp-file-test` saves twice. Only the cache file
   remains.
2. `save-cache-failure-keeps-previous-cache-test` saves once, then makes the
   next write fail after two characters. The cache file is unchanged and the
   temp file is gone.

The second test fails against the previous bare `spit` and passes with this
change. The namespace runs 34 tests and 92 assertions with no failures.

## Deployment plan

No configuration or data change.

## Known follow-up

`context_cache.clj` already has eight layers on `main`, five over the budget
of three (SL003). This change adds none.

## Related issues/PRs

Based on `main`. No dependencies.

## Checklist

- [x] Regression test fails before the fix and passes after it
- [x] Merged with current `main`
- [ ] CI green on the final head
- [ ] Review threads resolved
