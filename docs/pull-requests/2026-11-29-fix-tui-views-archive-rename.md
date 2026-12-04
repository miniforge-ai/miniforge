<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(tui-views): treat a failed archive move as an error and keep its index entry

## Overview

`archive-single-workflow` moved a workflow's event file with
`File/renameTo` and ignored the result. It now uses `Files/move`, which
throws when the move fails.

## Motivation

`File/renameTo` returns false on failure and does not throw. A failed
move was counted as archived. The workflow was then removed from the
index while its event file stayed where it was, so the TUI no longer
listed a run whose events were still on disk.

## Changes in detail

- `Files/move` with `REPLACE_EXISTING` replaces `renameTo`. A plain
  file at the destination is still replaced, as a POSIX rename does.
- A failed move throws into the existing `catch`. The error is recorded
  with the workflow id, the count is not raised, and the index entry is
  kept.

## Testing plan

`persistence_test.clj` adds two tests:

- A successful archive moves the file and counts it.
- A move that fails, because a non-empty directory sits at the
  destination, reports one error. The source file and the index entry
  both stay.

The second test fails three assertions against `renameTo` and passes
with this change. The namespace runs 15 tests and 59 assertions with no
failures.

## Deployment plan

No configuration or data change.

## Known follow-up

`persistence.clj` already has nine layers on `main`, six over the
budget of three (SL003). This change adds none. The local commit gate
blocks further edits to the file until the namespace is split.

## Related issues/PRs

Based on `main`. No dependencies.

## Checklist

- [x] Regression test fails before the fix and passes after it
- [x] Merged with current `main`
- [ ] CI green on the final head
- [ ] Review threads resolved
