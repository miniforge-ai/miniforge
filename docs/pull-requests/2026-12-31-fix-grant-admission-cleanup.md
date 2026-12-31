<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(execution-grant): preserve failures across admission lock cleanup

## Overview

A channel close must not hide a fatal error from a transport start.

Base branch: `main`. Depends on: none. This is the grant-store prerequisite
for #3072.

## Motivation

An admission callback and channel close can both throw. Plain `with-open`
can replace the callback error with a close exception.

## Changes in detail

The grant store uses the resource cleanup interface to preserve fatal
priority. It captures the callback result separately because cleanup
discards return values. Lock order and publication checks stay the same.
The admission API and storage format do not change.

## Testing plan

Use a real temporary admission lock and inject an exception after closing
the file channel. Verify primary and suppressed failures, single submission,
interrupt restoration, reacquisition, and unchanged return values including
false and nil. A close error after a successful callback still propagates.

## Deployment plan

No configuration or storage migration is required.

## Related issues and PRs

[Native load creation handoff #3072](https://github.com/miniforge-ai/miniforge/pull/3072)

## Checklist

- [x] Validate admission cleanup on the JVM and Babashka (62 tests,
  566 assertions on each).
- [ ] Verify CI and both reviews on the signed head.
