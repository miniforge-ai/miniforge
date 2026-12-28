<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(sandbox) — Retain delayed create observations from their recording time

## Overview

Keep the original admission time when the first journal write happens later.

## Motivation

An outage can separate acceptance from observation. Starting retention at admission
would let a late record expire before its full year in the journal.

## Changes in Detail

The class 1 lifecycle interface accepts a trusted admission instant alongside the recording clock.
The first event keeps both instants. The signed state retains the recording time for an exact
retry after expiry. Provisioning, settlement and verification preserve the original request time.

## Testing Plan

Delay recording by two days, complete verification and read the resulting history.
Check the retention boundary, an identical retry after expiry and refusal of a changed request.
Check the earlier single-clock call as well.

## Deployment Plan

Upgrade journal readers and writers together before supplying a separate admission time.
Existing single-clock histories remain valid. Drain writes before rollback and preserve
delayed histories for a compatible reader.

## Related Issues/PRs

- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Create admission and replay](https://github.com/miniforge-ai/miniforge/pull/3563)

## Checklist

- [x] Keep retention tied to the actual recording clock.
- [x] Cover retries before and after expiry.
