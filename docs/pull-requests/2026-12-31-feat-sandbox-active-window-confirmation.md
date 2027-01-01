<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Confirm a lease within its access window

## Overview

Let private local binding checks obtain a lease and its effective
deadline from a single controller observation. API surface class 1.

## Motivation

A local Orders binding check first asked whether the access window
was open. It then asked the controller for the same lease again.
This repeated provider reads and could return the longer controller
expiry when the independent access decision ended sooner.

## Changes in Detail

The new callback uses the same window as the existing predicate.
It checks the exact target, confirms the current lease and grant,
then checks the access window again. Only a successful check returns
the original lease and the earlier access deadline. Each call needs
its own live controller observation. The controller and service still
enforce cancellation, receipt capacity and withdrawal.

## Testing Plan

Count the live observations. Reject a stale generation without a
provider read. Check consecutive successes and then revoke the grant.
Advance the clock to expiry during a controller read. Verify denial
after withdrawal and preserve the tests for publication pressure.

## Deployment Plan

Use the callback under the original service lock when confirming an
object binding. Check current authority separately on every use. Keep
the deadline local to that check. Never persist an observation as a
new grant. Existing predicate callers can continue unchanged. Roll
back by stopping new admissions, draining the service and restoring
the previous caller. Preserve the withdrawal records.

## Related Issues/PRs

- [Standalone lifecycle](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Controller window](https://github.com/miniforge-ai/miniforge/pull/3781)

## Checklist

- [x] Keep the existing access deadline and receipt limit.
- [x] Observe the controller once per binding check.
- [x] Verify denial on revocation, expiry and withdrawal.
