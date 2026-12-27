<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(ledger-store) — Compare a complete record before replacement

## Overview

Add an optional internal class 1 EDN protocol for replacing an existing row.
It compares both the revision and the value from `read-entry`.

## Motivation

Two environment stores can have the same key and revision. If one directory
replaces the other between confirmation and payment, a revision check alone
allows a write to the wrong environment. The caller needs to compare the
scope it authorized as part of the write.

## Changes in Detail

- Add `ReplaceEntry` for memory and file ledgers. A missing row, different
  value or different revision returns a conflict. Insert through `write-entry!`.
- Compare the complete read under the file ledger's key lock or in the
  memory ledger's atomic update. Keep the existing publication and recovery path.
- Forward replacement on pinned confirming stores when the backend implements
  the protocol. Check the generation on each side of the operation.
- Retain the public behavior of revision-only writes and the existing file format.

## Testing Plan

Exercise absent, malformed, stale and mismatched rows. Verify the winning
write advances exactly one revision. Check the pinned file and journal
capabilities. Swap the directories of two synthetic stores after confirmation
in the orders tests. Run the ledger and cancellation suites and Polylith tests.

## Deployment Plan

Keep the original store generation in trusted storage. Protect the parent
directory and exclude administrative moves during writes. Equal rows cannot
identify different physical stores. Callers must still enforce the generation
and authority checks. Stop callers of the new protocol before rollback.

## Related Issues/PRs

- [Orders review](https://github.com/miniforge-ai/miniforge/pull/3463#discussion_r5059932996)
- [Sandbox data](https://github.com/miniforge-ai/miniforge/issues/3166)
- [Confirmation capability](https://github.com/miniforge-ai/miniforge/pull/3466)

## Checklist

- [x] Keep the existing ledger interfaces compatible.
- [x] Require a positive revision and compare the full entry.
- [x] Exercise both supported and unsupported backends.
