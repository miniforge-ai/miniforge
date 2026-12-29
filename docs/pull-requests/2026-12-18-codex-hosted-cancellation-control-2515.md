<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-runner): reconcile hosted cancellation through durable leases

## Overview

An application adapter for the job-service provider-control port requests cancellation against an exact hosted placement
and retains a correlated receipt after verified cleanup.

## Motivation

A native process signal alone does not fence hosted authority or establish verified cleanup after a lost response.

## Changes in detail

- Bind cancellation to the current authorized scope, run, attempt and placement.
- Use the pinned environment's cancellation and existing placement cleanup operations.
- Record the original target and final proof in a durable ledger for replay.

## Testing plan

- `clojure -M:dev:test` with `ai.miniforge.job-runner-environment.cancellation-test` exercises refusal of stale targets,
  incomplete cleanup and stable replay.
- From `projects/agent-environments`, `clojure -M:integration` with
  `ai.miniforge.agent-environments.hosted-cancellation-test` uses a fake environment provider and durable file ledgers.
  It withdraws two turn credentials and loses the final receipt publication after cleanup, then reconciles the original
  target with a fresh authority and receipt-store instance through proof reading alone. A job-service test verifies that
  receipt reading advances a cancelled control after the run records a terminal execution event.
- These synthetic tests exercise Miniforge's adapter and durable control path. They provide no live EKS or native
  process-tree qualification evidence.

## Deployment plan

Application composition supplies `with-current-placement!`, which rechecks the current policy and job revision and
serializes against attempt replacement. It also supplies the original acknowledged receipt-store pin and can retrieve
the exact retained handoff after cleanup. The adapter can then be selected for cancel controls. The job-service records
applied and verified in separate reconciliations. This adapter deliberately publishes the first proof only after cleanup
has been verified. If receipt publication fails, the read callback uses the exact settled placement and verified
lease deletion to publish the retained receipt without repeating cancellation or requiring a live job revision.
The lookup reads only the exact placement ID from the pinned authority ledger and works independently of #3110.
Receipt stores support exact entry confirmation. Existing rows are reconfirmed against their pinned generation before
they can authorize dispatch or supply a proof. The integration test also exercises a post-rename publication failure,
failed rollback, and a fresh reader that cannot confirm the visible proof. It also interrupts acknowledgement of the
closing and settled placement markers. A read resumes only the already recorded matching closing or settled
publication before using acknowledged settlement evidence. A durably closing placement can reconcile the same
fenced cleanup after execution becomes terminal, including when a provider outage postponed release.
Live provider qualification remains under #2515.

## Related issues and PRs

- Refs #2515
- Depends on merged #3090 and #3098.
- Base branch: `main`.

## Checklist

- [x] Focused synthetic unit and integration tests pass.
- [x] Normal pre-commit checks pass.
- [x] Adversarial and rules reviews complete.
