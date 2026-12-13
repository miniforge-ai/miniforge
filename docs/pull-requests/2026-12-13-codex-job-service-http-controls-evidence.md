<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-service-http): expose controls and evidence metadata

## Overview

Part of #2508. Connect the control submission and status operations and
the artifact and receipt metadata reads to v1 HTTP.

## Motivation

The client needs a typed acknowledgement and a way to read run evidence
through the same authenticated job service.

## Changes in Detail

- Route control submission and inspection through the authenticated service.
  A queued control receives 202. A replay of a progressed control returns
  its current state.
- Project artifact or receipt metadata through the corresponding v1 schemas.
  The routes use the service's run authorization and trusted reader.

## Testing Plan

Run the HTTP and contract tests. Check signed targets, UUID routing, state
acknowledgement, scoped refusal mapping and closed response records.

## Deployment Plan

The deployment must supply its trusted target and evidence providers.
Control reconciliation and artifact content delivery remain separate work.
