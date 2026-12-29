<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Match local orders containers to runtime observations

## Overview

This API surface class 1 adapter checks the initial shared-kernel orders
placement against independent Kubernetes and containerd observations.

## Motivation

A pod specification describes requested resources. The runtime can apply
different limits or replace a container. Name and list position alone
cannot identify which running container owns each limit.

## Changes in Detail

Match the active namespace to the provider profile hash and the running
pod to the approved node and original workload UID. Reject dedicated
worker placement tags on either resource. Compare the owner, tenant, task, run, isolation and generation.
Refuse sidecars, missing containers and ambiguous identities. Join each
ready status to a running runtime record by full container ID and verify
the pod name, namespace and UID.

Normalize the quantities the provider emits. Use the applied budget
checker for the three roles, their total, CPU quotas and memory limits.
Ephemeral storage here covers the assigned limit only.

## Testing Plan

Reorder runtime records. Change the profile hash, change identity
labels, mark the namespace terminating and introduce a stale container.
Check resource mismatches and unsupported units.

## Deployment Plan

A trusted observer must authenticate both sources, pin the runtime node,
obtain fresh observations for the challenge and decode bounded JSON
without duplicate keys. Keep the raw observations private. Check the
image, runtime isolation, storage enforcement and authority separately.
Withhold readiness on a missing or conflicting reading. On rollback
keep that refusal in place until an equivalent observer is available.

## Related Issues/PRs

- [Service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Applied budgets](https://github.com/miniforge-ai/miniforge/pull/3581)

## Checklist

- [x] Join by full runtime identity.
- [x] Check the local profile and reject hosted placement tags.
