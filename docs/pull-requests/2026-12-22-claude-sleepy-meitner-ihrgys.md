<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(connector-edgar): serialize the rate limiter across concurrent callers

## Overview

EDGAR callers in one process now take turns at the rate limiter.

## Motivation

`rate-limit!` read the shared last-request time, slept, then wrote it back
with no lock. Concurrent callers read the same time, skipped the wait and
together went over the SEC request budget.

## Changes in Detail

- `impl.clj`: hold a lock on the shared timestamp from the read to the write.
  The HTTP request runs outside the lock.
- `rate_limit_test.clj`: start six callers against a stubbed limiter that
  holds the first one in, and assert that the other five wait at the lock.
  The test waits on thread states. A 10-second limit ends it if a broken
  limiter never settles, and a caller that throws fails the test.

## Testing Plan

The new test fails on the old code with six callers inside at once and passes
with the lock. CI runs the full suite.

## Deployment Plan

Merge. No configuration change.

## Related Issues/PRs

None.

## Checklist

- [x] Regression test added
