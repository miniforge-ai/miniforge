<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-service): launch newly admitted jobs

## Overview

PR B for #2508 connects durable admission to the JobRunner port. It builds on #2846 and #2851.
Base branch is `main`.

## Motivation

A successful submission should start a job through the runner while preserving the stored run ID across retries.

## Changes in Detail

- Store the validated original request before asking the runner to queue the winning admission.
- Bind the claim to the admission revision. Fence the outcome to the claimed attempt and retry bounded
  revision conflicts from other state changes.
- Keep a run admitted when its initial enqueue fails. Report the failure to the injected execution log with
  the run ID, stage and subtype. Recovery will pick up admitted jobs that never ran.
- Replays and conflicting requests do not queue launches.

## Testing Plan

Exercise winning and replayed submissions, conflicting requests, stale claims and failed enqueue using the
service through its public interface and the JobStore in memory.

## Deployment Plan

The opt-in service constructor now requires a JobRunner. The service composition supplies the concrete runner.
Restart reconciliation and controls remain follow-up work.
