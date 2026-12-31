<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Read local environment activity

## Overview

Give an authorized operator a page of event IDs, operation IDs, timestamps
and types for one environment. This internal function exposes no payload,
lease, log, hidden row count or operation position.

## Motivation

One environment can span multiple operations. The activity feed has
its own cursor because each reader may see a different set of events.
Use operation replay to establish continuity for a single operation.

## Changes in Detail

Check access before loading and again before returning. Validate the
tenant, environment and observation shape, then filter each event under
current authority. Sign the visible prefix and current reader scope.
Changing the prefix invalidates the cursor. A hidden event consumes
no page space. Bound the snapshot with a configured scan limit and
return up to 32 visible events per page.

## Testing Plan

Exercise appends, prefix changes, malformed observations, denial during
delivery, cross-session and cross-environment reuse, excessive scans
and key outages. Try each cursor against the other reader.

## Deployment Plan

No endpoint is enabled. Under the authority lock, supply a protected key.
Supply a complete, bounded snapshot of authenticated observations in append
order. Provide fresh decisions for the environment and each operation. Bind
the scope to the authenticated request and effective policy. Hold the
lock through delivery. Refuse incomplete or over-limit snapshots.
Roll back by removing the reader. Existing operation cursors still work.

## Related Issues/PRs

Part of the [Sandbox service](https://github.com/miniforge-ai/miniforge/issues/3167).

## Checklist

- [x] Keep activity separate from operation replay.
- [x] Apply visibility rules before pagination.
- [x] Fail closed on unavailable authority.
