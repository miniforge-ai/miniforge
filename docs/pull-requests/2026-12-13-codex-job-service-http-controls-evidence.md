<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-service-http): expose scoped controls and verified evidence

## Overview

Part of #2508. Expose control submission and status, evidence references,
and verified artifact downloads in the v1 HTTP API.

## Motivation

The client needs a typed acknowledgement and a way to read run evidence
through the same authenticated job service.

## Changes in Detail

- Route control submission and inspection through the authenticated service.
  A queued control receives 202. A replay of a progressed control returns
  its current state.
- Project artifact or receipt metadata through the corresponding v1 schemas.
  The routes use the service's run authorization and trusted reader.
- Send an authorized artifact as a private attachment after the service
  verifies its length and digest.
- Return HTTP 422 with a specific error message when a runner cannot
  enforce the requested resources.

## Testing Plan

Run the HTTP and contract tests. Check signed targets, UUID routing, state
acknowledgement, scoped refusal mapping and closed response records.

## Deployment Plan

The deployment supplies trusted target and evidence providers and sets an
artifact download size limit. A trusted supervisor advances queued control
effects.

## Dependencies

- #2886 provides scoped, durable control operations.
- #2879 and #2881 provide authorized evidence and verified content.
- #2888 provides the hosted service. Run the checks on main after these
  prerequisites land.
