<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(sandbox) — Distinguish damaged ledger records from file access failures

## Overview

Classify file record failures consistently at the ledger boundary.

## Motivation

A damaged admission should stay hidden. A temporary read outage leaves the result of a create uncertain.
The local operation handler needs to distinguish the two without parsing exception messages.

## Changes in Detail

Keep the existing ledger unavailable reason. Use the operation field in its private data to
distinguish a decode refusal from a file read failure. Classify malformed UTF-8, invalid EDN,
misplaced records and trailing data consistently. Preserve the absent value for a missing file.
The storage format and public protocols stay the same.

## Testing Plan

Read real files containing invalid bytes, incomplete EDN, invalid shapes and trailing content.
Copy a sibling record over the requested key. Put a directory at a record path and confirm that
the file read fails while the ledger identity remains healthy.

## Deployment Plan

Update the file ledger before deploying the operation handler. Keep diagnostic paths private.
On rollback, retain all entries. Older readers can still read every valid record.

## Related Issues/PRs

- [Operation handler](https://github.com/miniforge-ai/miniforge/pull/3563)
- [Standalone service](https://github.com/miniforge-ai/miniforge/issues/3167)

## Checklist

- [x] Preserve the public unavailability reason.
- [x] Cover damaged records and a real file access failure.
