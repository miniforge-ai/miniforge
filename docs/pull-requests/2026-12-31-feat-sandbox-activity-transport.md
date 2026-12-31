<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Validate local activity pages

## Overview

Adapt one authenticated environment activity read to the local handler
and validate the resulting page for the client. The decoder has API
surface class 2. The handler is internal to the HTTP base.

## Motivation

A reader following an environment across operations needs to resume
after a disconnect without learning about hidden events. A page for
another environment must never appear in that history.

## Changes in Detail

Match the request to the current caller, tenant, principal and session.
Bind the activity cursor to the installation epoch and both policy
revisions. Delegate visibility checks and paging to the lifecycle
component. Require a closed response containing distinct event IDs.
Reject a cursor that advances on an empty continuation or repeats on a
nonempty one.

## Testing Plan

Read a page, pass over a hidden event and resume at the end. Change
the epoch, tenant, caller, policy and decision. Verify that incomplete
authority prevents all observations. Try crossed pages, duplicate
events, malformed timestamps, extra payload fields and oversized input.

## Deployment Plan

Register the handler only behind an authenticated local route with a
current policy snapshot. Hold the authority lock through delivery.
Supply a bounded source and an explicit decision per observation.
Apply the transport response limit before sending a page. Disable
registration for rollback. This change leaves routes disabled and
requires no store migration.

## Related Issues/PRs

- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Authorized activity](https://github.com/miniforge-ai/miniforge/pull/3769)

## Checklist

- [x] Check authority before reading.
- [x] Reject invalid continuations and payloads.
- [x] Preserve separate operation replay.
