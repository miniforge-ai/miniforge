<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-service): fence durable admission and claim writes

## Overview

Part of #2508. A deployment can serialize new admission and claim persistence
with its transition to shutdown.

## Motivation

A readiness probe may be in flight while a deployment stops accepting jobs.
The persistence operation needs its own lifecycle check.

## Changes in Detail

Pass each new admission and claim write through the deployment's optional
synchronous fence. Committed status remains readable.

## Testing Plan

Run the job-service brick tests. Verify the fence refuses new durable writes
and workers cannot claim an already admitted run after it closes.

## Deployment Plan

A hosting adapter supplies the fence and closes it under the same lock it
uses to commit admission and claim writes.
