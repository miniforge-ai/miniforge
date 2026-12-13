<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-runner): require support for explicit resource limits

## Overview

Part of #2508. A launch can carry the CPU and memory limits requested
under the existing submit contract.

## Motivation

A workflow runner must be able to enforce the requested limits before it
takes the launch.

## Changes in Detail

- Add a capability check and preserve the typed limits on supported launches.
- Give the in-process adapter a dedicated resource-aware driver. Refuse
  explicit limits before enqueue when no such driver is configured.

## Testing Plan

Run the job-runner tests and integration conformance. The resource regression
verifies a refusal before claim and the exact arguments to a limited driver.

## Deployment Plan

Provide the limited driver only when the deployment can enforce per-run limits.
The hosted service will use the capability check before durable admission.
