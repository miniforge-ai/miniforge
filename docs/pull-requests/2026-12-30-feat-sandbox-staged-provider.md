<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Separate provider submission from readiness

## Overview

Add an optional staged provider protocol and a controller entry point
for the first standalone shared-kernel allocation.

## Motivation

A service must serialize authorization and submission with withdrawal.
A long readiness wait inside that critical section can delay a stop or
an unrelated read. Starting the entire acquisition in the background
would allow creation after the authorization fence has been released.

## Changes in Detail

A staged acquisition refuses an existing key inside the same ledger
operation that reserves it. It checks the retained grant before launch.
Kubernetes submits the namespace, access and workload requests before
returning a delay. Its owner finishes the bounded wait, independent pod
read, settlement and any failure cleanup outside the service fence.
The original synchronous API still waits for completion. Neither API
grants ongoing permission to use a resource.

## Testing Plan

Check the exact sequence of Kubernetes calls before and after the wait.
Observe one settlement across repeat reads and one cleanup after partial
failure. Exercise revocation and refusal before reservation, duplicate
submission, release and attempted successor allocation. Run the ordinary
controller and provider suites too.

## Deployment Plan

Opt in only with a staged provider and protected lease store. Keep
operation ownership through observation. Always consume a returned handle
after releasing the service fence. Reconcile lost results before further
action. On rollback stop new submissions, drain outstanding waits and
retain uncertain entries. No data or wire migration is required.

## Related Issues/PRs

- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Create handoff](https://github.com/miniforge-ai/miniforge/pull/3750)
