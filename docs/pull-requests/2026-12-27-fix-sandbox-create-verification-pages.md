<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(sandbox) — Verify a completed create across event pages

## Overview

The local client can confirm a ready snapshot even when the service splits its history across several replies.

## Motivation

The seven events for a successful create exceed the 1 KiB response limit.
A reader that expects all seven in the first reply cannot confirm that create.

## Changes in Detail

The reader accepts the original single response or a sequence of up to seven pages.
It checks the size of each response and follows the request cursors from the start of the stream.
Each page must advance the stream. All seven event IDs must be distinct.
The final cursor must match the ready snapshot.

## Testing Plan

Check a single page and seven separate pages. Reject gaps, repeated cursors, oversized replies
and histories that end at a different snapshot. Exercise the signed local service with a 1 KiB limit.

## Deployment Plan

Keep one authenticated session for the snapshot and all event requests.
Pass the cursor used for each request alongside its response bytes.
If a page is missing, withhold confirmation. Existing single-page callers need no changes.

## Related Issues/PRs

- [Create verification](https://github.com/miniforge-ai/miniforge/pull/3583)
- [Local operations and bounded replay](https://github.com/miniforge-ai/miniforge/pull/3563)

## Checklist

- [x] Preserve single-page verification.
- [x] Reject incomplete histories even when the snapshot says ready.
