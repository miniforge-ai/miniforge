<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent-environment-kubernetes): observe current container exits on the original Pod

## Overview

Add a read-only class 1 provider operation for N11 §4.4. Stacked on #3086. No live deployment or experiment.

## Motivation

An acknowledgment of deletion or the absence of the API object cannot demonstrate that a workload stopped.
The host needs positive evidence tied to the acquired environment before reporting a confirmed container exit.

## Changes in detail

Use a single pinned endpoint and bounded operation. Verify the retained lease against the environment request,
cluster and namespace identity, generation, original Pod UID, labels and controller reference. Require a terminal
phase and current exit evidence for every regular, init and ephemeral container. Reject stale status, missing
groups and duplicate identities. Return only the lease, workload UID, observed revision and disposition.

The trusted controller must supply the original environment from its protected ledger. This operation does not
authorize or perform deletion, prove credential or egress isolation, cover sibling Pods, or authorize restart.
If terminal status disappeared before it could be observed, confirmation requires independent provider evidence.

## Testing plan

Use scripted kubectl responses to verify the exact terminal case, uncertain reads, replacement identities,
incomplete statuses and a still-running sidecar. Assert that no command mutates the cluster.
