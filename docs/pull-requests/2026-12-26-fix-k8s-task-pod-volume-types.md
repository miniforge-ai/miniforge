<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(dag-executor): a task pod may have only volume types that hold no credential

## Overview

`mount-disabled?` now allows a task pod only `emptyDir`, `configMap`, `downwardAPI` and `projected` volumes, and a
projected volume only `configMap`, `downwardAPI` and `clusterTrustBundle` sources. Any other type is refused.

## Motivation

The check named the types it refused: a Secret and a service-account token. Other types can bring in a credential
without naming a Secret. A CSI driver can fetch one, a host path can reach another pod's token, and a claim or a
network file system holds whatever was put there. A type that a later Kubernetes adds would pass too.

## Changes in Detail

1. `kubernetes_task_token.clj`: `volume-kinds` and `projected-sources` name what is allowed. The checks on `env` and
   `envFrom` are unchanged, and so are the callers.
2. `kubernetes_pod_fixtures.clj`: `secret-placements` gains the other types, which the job creation and admission
   tests read too.
3. `specs/normative/N11-delta-2-egress-control.md`: §10 item 5 states the rule, and Annex A follows it. Source:
   operator decision of 2026-12-26.

## Testing Plan

1. `kubernetes_task_token_test`: each allowed type passes, and each other type is refused, one Kubernetes does not
   have included. Seven of the refusals fail without the change.
2. `kubernetes_admission_test` and `kubernetes_job_creation_test` refuse the same placements.
3. `kubernetes_session_mount_test`, unchanged: miniforge's own Job, which has only `emptyDir` volumes, still passes.

The first ran locally. The others run in CI.

## Deployment Plan

No configuration change. A cluster whose admission control adds another volume type to the task pod now fails
acquisition, with `:receipt-mismatch` or `:pod-token-unconfirmed`.

## Related Issues/PRs

1. #3435 made the check refuse Secrets.

## Checklist

- [x] Tests added, and seen to fail without the change
- [x] No more than three layers per namespace
