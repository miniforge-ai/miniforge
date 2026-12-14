<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-service): enforce the requested resource limits during admission

## Overview

Part of #2508. Pass admitted resource limits to the runner and refuse a request
with limits when the configured runner cannot enforce them.

## Motivation

A submitter requesting resource limits needs a clear answer before durable
admission. The worker must receive the same limits that admission evaluated.

## Changes in Detail

- Check runner capability after enforcing service ceilings.
- Keep the validated resource map on the launch.

## Testing Plan

Run the service tests. Verify that an incapable runner leaves the ledger empty
and that a supported driver sees the exact limits from an admitted request.
The signed loopback test also expects HTTP 422 with the resource-specific
message, an empty job store, and no worker invocation.

## Deployment Plan

Configure a resource-aware driver in deployments that accept explicit limits.
