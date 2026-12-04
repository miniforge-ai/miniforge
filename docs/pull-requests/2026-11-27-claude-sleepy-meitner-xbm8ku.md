<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(web-dashboard): confine the legacy workflow event file to the events dir

## Overview

`workflow-event-file` built `<events-dir>/<workflow-id>.edn` from the
raw workflow id. It now builds the name from the id's safe path
segment.

## Motivation

The `/events` handler parses `workflow-id` with `parse-uuid`, so a
traversal id such as `../secret` becomes nil before it reaches
`get-events`. No HTTP exploit is demonstrated. `workflow-event-file`
itself still trusted its argument, so any other caller passing a raw id
could name a file outside the events directory. The sibling reader in
`event-stream` already reduces an id to a safe segment. This change is
resolver-level defense-in-depth.

## Changes in detail

- `event-stream` exports `workflow-id-segment` through its interface.
  It is a pass-through to the function the sinks and the reader use.
- `sources/workflow-event-file` names the file with that segment. A
  UUID or a plain name maps to itself, so existing files still resolve.
  An id with a separator or `..` maps to a hashed name inside the
  events directory.

## Testing plan

`get-events-rejects-path-traversal-workflow-id-test` puts a file beside
the events directory holding an event whose id is `../secret`. A query
for that id returns no events, and the resolved file is not the outside
file. Both assertions fail when the raw id is used. The namespace runs
7 tests and 29 assertions with no failures.

## Deployment plan

No configuration or data change.

## Related issues/PRs

Based on `main`. Same class of fix as #2295, which did this for the
event-stream reader.

## Checklist

- [x] Regression test fails before the fix and passes after it
- [x] Merged with current `main`
- [ ] CI green on the final head
- [ ] Review threads resolved
