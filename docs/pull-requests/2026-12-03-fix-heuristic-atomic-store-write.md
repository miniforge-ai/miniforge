<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(heuristic): write local store values atomically

## Overview

`LocalFileStore/put-value` now writes a value to a sibling temp file and
moves it into place.

## Motivation

`put-value` wrote the target file with a bare `spit`. A crash or kill
during the write left a truncated `.edn` file. `get-value` then threw on
`edn/read-string`, and the stored heuristic was lost.

## Changes in detail

1. `write-atomically!` writes the content to a `.tmp` file beside the
   target. `list-keys` only reports `.edn` files, so it never lists the
   temp file.
2. An existing entry that is a symlink is resolved first. The write then
   updates the file the link points at and keeps the link.
3. For an existing entry on a POSIX filesystem, the temp file is created
   with the entry's permissions. An overwrite keeps the entry's mode.
4. `move-into-place!` moves the temp file over the target with
   `ATOMIC_MOVE` and `REPLACE_EXISTING`.
5. When the filesystem cannot move atomically, it retries with
   `REPLACE_EXISTING` alone. Any other failure propagates.
6. The unsupported-move exception is matched by class name. Babashka
   loads this namespace and cannot resolve that class in a `catch`.
7. The temp file is deleted when the write or the move fails.

One behavior differs for new entries. `Files/createTempFile` creates an
owner-only file, so a new entry is now mode 0600 on POSIX. A bare `spit`
created it with the process umask.

## Testing plan

`store_test.clj` is new and has four tests:

1. A value round-trips, an overwrite replaces it, and no temp file
   remains.
2. An overwrite that fails after two characters throws. The previous
   value still reads back and the temp file is gone.
3. An entry with mode `rw-r-----` keeps that mode after an overwrite.
4. An overwrite through a symlinked entry updates the linked file and
   keeps the link.

Test 2 errors against the previous bare `spit`. Tests 3 and 4 fail
against the first version of this change. The namespace runs 4 tests
and 11 assertions with no failures.

The plain-replace retry has no committed test. `Files/move` is a static
call and the temp file is always beside the target, so the test cannot
make the atomic move fail. A local run with a temporary seam around
`Files/move` confirmed the retry stores the new value.

## Deployment plan

No configuration or data change. Existing store files are read as
before. Nothing in the repository creates a `:local` store today; the
default store is in memory.

## Known follow-up

`store.clj` has no layer annotations on `main`. The local commit gate
annotates it on the next staged edit and then counts seven layers
against a budget of three (SL003). The namespace needs a split before
that gate accepts further edits. A test seam for the retry belongs in
that split.

## Related issues/PRs

Based on `main`. No dependencies.

## Checklist

- [x] Regression test fails before the fix and passes after it
- [x] Merged with current `main`
- [ ] CI green on the final head
- [ ] Review threads resolved
