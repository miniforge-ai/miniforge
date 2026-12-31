<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Confirm removal from an independent orders inventory

## Overview

The local cleanup observer checks a fresh report against the original
orders allocation. The cleanup controller retains the authority to act.

## Motivation

Namespace deletion can finish before the node releases its containers
and volumes. A successful delete response alone leaves cleanup uncertain.

## Changes in Detail

Match the installation, operation, owner, first lease, node and workload.
Require the cluster and namespace UIDs recorded for that lease and an
exact response to the controller's current challenge.

Report withdrawal for a matching present namespace only after both
execution and preview access have stopped. Confirm absence only after
the authenticated reader reports a missing namespace and zero remaining
Kubernetes objects, runtime sandboxes, containers and volumes.
Incomplete evidence leaves cleanup unconfirmed.

## Testing Plan

Change the challenge, generation, ownership, namespace, workload,
execution and preview states. Omit each inventory field and let each
resource linger independently. Give a malformed target to a reader
that must never be called. Confirm the exact complete report last.

## Deployment Plan

Supply the observer only to the independently authorized cleanup path.
Pin the installation and require a trusted reader that authenticates
fresh, complete inventory from the target cluster and node. Reject
partial scans, namespace replacement and stale generation at collection.
Keep the cleanup decision, audit and final outcome separate. On rollback,
keep uncertain operations pending for independent reconciliation.

## Related Issues/PRs

- [Standalone authority](https://github.com/miniforge-ai/miniforge/issues/3165)
- [Local lifecycle](https://github.com/miniforge-ai/miniforge/issues/3167)

## Checklist

- [x] Withhold absence on lingering runtime or storage records.
- [x] Require the original scope and current observation challenge.
- [x] Preserve independent cleanup authorization.
