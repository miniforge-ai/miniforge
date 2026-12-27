<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Read one authorized operation event page

## Overview

Validate a v1 operation page against the requested tenant, operation and last consumed position.

## Motivation

A client that accepts a partial page can skip evidence when it saves the next cursor.
A position alone cannot distinguish two operations or detect a repeated event ID.

## Changes in Detail

API surface class 2 accepts trusted scope, the prior watermark, a byte limit and authenticated bytes.
Check each event against N3. Require consecutive positions, unique event IDs within the page and a bounded
cursor. Once a source or destination appears, require the same reference through the end of the page.
Allow up to 100 events and retain the existing JSON limits on single observations and mutations.

## Testing Plan

Exercise all seven event types, empty and full pages, resumption and the final safe position.
Reject foreign scope, invalid bytes, unknown fields, duplicate identities, gaps, overflow and changing targets.
Run the focused lifecycle checks, lint, Polylith and the stable test suite.

## Deployment Plan

Use only with authenticated operation replies after negotiation. Reauthorize each request.
Retain the matching position with each cursor. Check identity and continuity across pages before
advancing either. On refusal keep the old position and fetch an authorized snapshot to recover.
This reader has no storage or provider effects. Disable the caller before rollback.

## Related Issues/PRs

- [Standalone service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Event contract](../../specs/normative/N3-delta-sandbox.md)
- [Replay](../../specs/normative/N5-delta-sandbox.md)

## Checklist

- [x] Keep event replay separate from environment activity.
- [x] Return a complete page or no result.
