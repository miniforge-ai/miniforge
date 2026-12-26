<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-service): authorize and queue controls

## Overview

Part of #2508. Store controls under their target run and actor after checking
the action's policy and exact expected state.

## Motivation

A server can acknowledge queued intent once it is durable. An effect outcome
requires separate evidence from reconciliation.

## Changes in Detail

- Resolve the actor server-side and apply the action-specific policy within the
  stored run's tenant. Report inaccessible runs as absent.
- Require healthy write and ownership evidence and confirmation of the
  current target. Fence the write to the requested job revision.
- Return the stored control on an identical replay. Refuse a control ID that
  names a different intent.

## Testing Plan

Run the job-service brick tests. Cover another principal, another tenant, stale
job and target revisions, durable queueing and idempotent replay.

## Deployment Plan

This adds the service operation. A trusted target resolver supplies lease and
approval checks. HTTP exposure and effect reconciliation are separate changes.
