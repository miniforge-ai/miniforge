<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(dag-executor): a task pod that draws on a Secret is refused

## Overview

`mount-disabled?`, which the Kubernetes executor applies to the Job template the API server returns and to the
running Pod, now also refuses a pod spec that draws on a Secret: a `secret` volume, a projected volume with a
`secret` source, or a container, init container or ephemeral container whose `env` uses `secretKeyRef` or whose
`envFrom` uses `secretRef`. N11-delta-2 §10 item 5 states the rule, and Annex A says what the check reads.

## Motivation

§10 item 5 keeps service-account tokens out of the task pod, since a token in the pod could be sent out through an
allowed host. A Secret's value in the pod carries the same risk, so the task pod draws on no Secret at all.
miniforge's own Job template uses only `emptyDir` volumes and literal env values, so the check needs no read of
any Secret on the cluster and no new permission.

## Changes in Detail

1. `protocols/impl/kubernetes_task_token.clj`:
   1. `mount-disabled?` keeps its two checks, `automountServiceAccountToken` false and no projected
      `serviceAccountToken` source, and adds three: no `secret` volume, no projected `secret` source, and no
      container in `containers`, `initContainers` or `ephemeralContainers` with an `env` entry from
      `secretKeyRef` or an `envFrom` entry from `secretRef`.
   2. Each list it reads must be absent or a vector of maps, as the API server returns it; any other shape is
      refused, as a projected volume's `sources` already was.
   3. Its callers are unchanged: job creation still answers `:job-creation-unconfirmed` with reason
      `:receipt-mismatch`, and the pod check still answers `:pod-token-unconfirmed`.
   4. The file gains the full Apache header.
2. `kubernetes_pod_fixtures.clj`: `secret-placements`, each way a pod spec can draw on a Secret, as the key it goes
   under and the items to add.
3. `specs/normative/N11-delta-2-egress-control.md`: §10 item 5 states the rule. Annex A says what the check reads.

## Testing Plan

1. `kubernetes_task_token_test.clj`, new: a spec with `emptyDir` and `configMap` volumes, literal, `configMap`
   and field env values, and a `configMap` envFrom passes; each Secret placement is refused, as is a projected
   service-account token; a list or entry in any other shape is refused.
2. `kubernetes_admission_test.clj`: each Secret placement on the observed Pod gives `:pod-token-unconfirmed`, with
   nothing cached and no delete.
3. `kubernetes_job_creation_test.clj`: each Secret placement on the returned Job template gives
   `:job-creation-unconfirmed` with reason `:receipt-mismatch`.
4. `kubernetes_session_mount_test.clj`, unchanged: miniforge's own Job template still passes `mount-disabled?`.
5. The four test files run 26 tests with 345 assertions and no failures. The new tests take under 60 ms each.
6. Mutants: 17, each killed. Each replaces one clause of the check with `true`, or drops one of the three
   container lists. They cover each refused key, each list the check reads, and each shape check on a list or its
   entries.

## Deployment Plan

No configuration change. A Kubernetes environment whose task pod draws on a Secret in one of those ways, from the
template or from an admission mutation, now fails acquisition.

### Scope

1. miniforge's own Job carries only `emptyDir` volumes: `build-job-spec` (`protocols/impl/kubernetes.clj`) writes a
   fixed list of four, and `acquire-environment!` passes it only the job name, namespace, image, workdir, literal
   env values and resources, so no config reaches the volume list.
2. The check does not read `imagePullSecrets`. The kubelet uses them to pull images, and no container can read
   them.

## Related Issues/PRs

1. #3192 — added the token check this PR extends.
2. #3359, merged — put Annex A on main; this PR's Annex A sentence says the check reads §10 item 5's list.

## Checklist

- [x] Apache header on every Clojure source this PR adds or whose header it changes
- [x] No more than three layers per namespace
- [x] Tests name the setup and the outcome
- [ ] Every Copilot finding fixed or answered
