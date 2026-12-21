<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-service): recover durable admissions

## Overview

Part of #2508, stacked on PR B (#2870) for the durable launch path.

## Motivation

A process can stop after saving admission and before the runner claims it. A trusted
supervisor needs a way to resume work with the stored request and current authorization.

## Changes in Detail

- Recover admitted rows within a supervisor's trusted scope after re-reading the stored
  owner, workflow, request and policy revision.
- Require explicit confirmation from the recovery authorizer and use the original
  revision-fenced claim. Report legacy rows with no saved request.

## Testing Plan

Run the job-service tests. Cover a refused initial enqueue, recovery after reconstructing
the service, cross-scope isolation, explicit authorization and the single winning claim.

## Deployment Plan

Call the trusted service method from a supervisor with an authority resolver. A separate
ownership reconciliation path is required for rows with a running attempt.
