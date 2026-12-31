<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-service) Bind hosted jobs to protected workflow admission

## Overview

A Class 1 internal EDN constructor binds each winning submission to one signed workflow identity.
The job store and the controller use the same logical run UUID.

## Motivation

A stored request can identify a job after a restart. Its attempt counter alone cannot authenticate
the workflow, its original principal or its admission policy.

## Changes in Detail

Use the digest of the complete submitted request as the intent declaration. Require the exact
workflow version, caller scope, policy revision and governed mode. Only the winning creation may
issue an identity under the write fence. Check the protected admission on replay, before queueing
and again before claiming work, including both recovery paths. Keep credentials and signing
capabilities out of the worker launch and public receipt.

## Testing Plan

Exercise submission, replay, a conflicting request, changed inputs, stale authority, failed issuance
and recovery with a local controller and the job runner port. Repeat the job service and profile checks.

## Deployment Plan

Use a dedicated protected store, qualified controller and a runner that enforces attempt ownership,
live grants and capsule requirements. Treat an unconfirmed reservation as unavailable and reconcile
it before proceeding. Keep the separate development service isolated. No provider or server activation.

## Related Issues/PRs

Covers the hosted job part of #2859 under N1 section 2.34 and N2 section 8.2. Uses #3096.

## Checklist

- [x] Keep one logical run ID through job admission and replay.
- [x] Check signed inputs before work and recovery.
- [x] Keep workflow ownership separate from the job attempt counter.
