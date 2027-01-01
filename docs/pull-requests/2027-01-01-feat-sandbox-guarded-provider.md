<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Keep guarded provider observations conclusive

## Overview

Bind an opt-in local Kubernetes acquisition and recovery to one
approved installation. API surface class 1.

## Motivation

A lost response can leave a healthy pod in a known namespace.
Treating an unreadable pod as unready can lead to unnecessary cleanup.
A different transport or workload configuration can also change what
a recovery worker sees.

## Changes in Detail

Pin the approved cluster, transport and workload profiles. Confirm
endpoint trust before each staged call and permission before namespace
submission. Require a conclusive pod read to report observed readiness
on the guarded path. Retain the reservation for authorized recovery
when submission or the final read is uncertain. Preserve ordinary
provider behavior.

## Testing Plan

Simulate loss of endpoint trust between namespace and pod reads.
Withdraw permission after staging and lose a reply after dispatch.
Compare failed, malformed, missing, unready and healthy results.
Run the controller and Kubernetes tests. Recheck the consuming Orders
worker in its own integration PR.

## Deployment Plan

Use a trusted local adapter only. Keep the normal provider for existing
callers. Supply a private runtime directory and independently approved
transport. Keep the original installation for recovery and rollback.
Stop new admissions and reconcile outstanding reservations before
replacing the adapter. Never treat an observation error as permission
to remove or adopt a workload.

If creation stopped before the pod access RoleBinding, keep the claim
pending on Forbidden. Stop admissions and have the separately authorized
installer verify the cluster and managed namespace inventory, then rerun
the standard access installation with the approved settings. Its backfill
restores the existing provider role in managed namespaces. Retry stale
reconciliation under fresh recovery authority. Only a successful named
read can establish that the pod is missing.

## Related Issues/PRs

- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Worker recovery](https://github.com/miniforge-ai/miniforge/pull/3825)
- [Orders acquisition](https://github.com/miniforge-ai/miniforge/pull/3803)

## Checklist

- [x] Keep ordinary provider callers independent.
- [x] Require a separate recovery decision.
- [x] Preserve uncertainty across partial reads.
