<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# docs(sandbox) — Plan the independent Sandbox rollout

## Overview

This work queue depends on the [N16 proposal](https://github.com/miniforge-ai/miniforge/pull/3178).
The theme remains planned. A ready marker means the queue has no remaining file dependency.
Implementation also requires approval of the applicable contracts.

## Motivation

The first local demonstration needs a reproducible application and a current authority check on each resource.
A separate server profile covers federated access and target-specific qualification.

## Changes in Detail

- Start the relation checker and definition resolver independently.
- Build enrollment and admission on the checker. Require protected local enrollment for the service.
- Compose the service with the resolver and admission contracts before administration, tools and packaging.
- Keep optional Incus qualification separate. Preserve the existing Jobs and pilot workstreams.

## Testing Plan

Parse all nine inputs and normalized payloads, check UUID uniqueness and reciprocal dependencies, and regenerate
the queue twice. Check the theme links and verify that only the two independent tasks start ready.

## Deployment Plan

Planning files only. No provider, installation, deployment or external release is enabled.

## Related Issues/PRs

[Delivery sequence and owners](https://github.com/miniforge-ai/miniforge/issues/3162)
and [companion supervision](https://github.com/miniforge-ai/miniforge-control/issues/378).

## Checklist

- [x] Map the nine tasks to the N16 theme.
- [x] Distinguish synthetic checks, real local evidence and server qualification.
