<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-service): recover one exact admission

## Overview

Part of #2508. A trusted supervisor can recover one identified durable
admission by full scope and run ID.

## Motivation

A host that pages pending candidates can recover a bounded number of jobs
without reopening every historical run in a scope.

## Changes in Detail

Re-read the exact candidate, reauthorize its stored scope and workflow,
and enqueue only while the run remains admitted.

## Testing Plan

Run the job-service tests. The single-candidate test denies a copied tenant
prefix, verifies the authority sees the exact scope, and makes any scope
listing fail the test.

## Deployment Plan

Feed exact scoped candidates from a bounded process-owned index or query.
Bulk scope recovery remains available for existing trusted callers.
