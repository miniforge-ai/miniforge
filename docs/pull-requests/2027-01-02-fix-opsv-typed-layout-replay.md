<!--
  Title: Miniforge.ai
  Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(event-stream): restore typed evidence links on file replay

## Overview

API surface class 1: internal Clojure callers in the TUI. Replay
reads the file sink's Transit JSON and returns EDN event maps.
No external API or wire format changes.

Let readers replay one workflow using the same types and order as
the live file subscription. This is the event-stream part of N7
evidence navigation.

## Motivation

The file sink writes UUIDs as Transit strings. The tail restored the
workflow ID but left its bundle ID as a string. A typed consumer could
lose the link even when the same workflow had valid evidence in memory.

## Changes in Detail

Restore canonical UUIDs at the typed reader boundary. Leave the raw
reader unchanged. Use the tail decoder and ordering for snapshots.
Resolve the workflow again to follow an archive move. Distinguish an
absent store from an empty, incomplete or foreign snapshot. Only the
first permits fallback to an older store.

## Testing Plan

Publish real file events. Check raw and typed values, invalid and
missing IDs, live and archived reads, a move during lookup, a foreign
event and an unreadable event. Run the reader and tail regressions
on Java and Babashka.

## Deployment Plan

No storage format or writer change. No cluster access.

## Related Issues/PRs

Addresses the shared reader prerequisite for [TUI replay](https://github.com/miniforge-ai/miniforge/pull/3850).

## Checklist

- [x] Validate both runtimes and failure paths.
- [x] Verify applicable standards and scope.
- [ ] Pass hosted CI and both current-head reviews.
