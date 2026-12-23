<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent-environment-kubernetes): refuse room and provider pods that take over 30 seconds to stop

## Overview

The admission policies `miniforge-agent-environment-room-pods` and
`miniforge-agent-environment-provider-pods` did not bound how long a pod may take to stop. A workload
holding the namespace key could have a Deployment or Job create a pod with a grace period of days; the
room policy checks the pods a controller creates, but not this field. A pod runs on through its grace
period once its namespace's deletion begins:

1. On Kubernetes 1.30 to 1.32, which the installer accepts, OrderedNamespaceDeletion is off by default.
   The deletion can then remove the room's NetworkPolicies while the pod still runs, so it runs
   unconfined.
2. From 1.33 the gate is on by default (GA and locked on from 1.34): pods are deleted first and the other
   resources wait for them. There, the pod holds the namespace's deletion open, and the provider's
   `deprovision` reports uncertain after `:kubernetes/delete-timeout-seconds` (120 by default).

Both policies now refuse a pod whose grace period is over 30 seconds, the Kubernetes default. The room
policy also bounds a liveness or startup probe's own grace period, which the kubelet uses when it stops a
container that fails the probe.

Cluster access: two admission policies refuse more pods. No API change.

## Layer

Kubernetes provider installation (`provider-rbac.yaml`) and its real-cluster tests.

## Motivation

A security review of a push flagged the missing bound. The room policy came with #2856 and the provider
pod policy with #2672 and #2763.

## Changes in Detail

1. `miniforge-agent-environment-room-pods`: a validation that the pod's
   `spec.terminationGracePeriodSeconds`, and the `terminationGracePeriodSeconds` of each container's
   liveness and startup probe, are absent or at most 30, with the message "room pods may take at most 30
   seconds to stop". It applies to every pod created in a keyed room by an account other than the
   provider's two, including the pods a ReplicaSet or Job controller creates.
2. `miniforge-agent-environment-provider-pods`: a validation that the pod's grace period is absent or at
   most 30, with the message "the provider may create only pods that take at most 30 seconds to stop".
   The policy already refuses liveness and startup probes. Its header comment names the bound.
3. Kind tests (first commit, no behavior change): `room_policy_test`'s request builders and reply
   predicates move unchanged into a new namespace, `room-requests`. In `room_policy_test`, three of them
   referred to others in their own layer, so staging any edit to the file made the stratum autofix stack
   them into four layers and fail the hook with SL003. The Clojure standard splits a namespace rather than
   flatten its strata.
4. Kind tests (second commit), with the bound, a day and the 31-second case as named values:
   1. `room_policy_test`: a pod with a grace period of 31 seconds or a day, or a liveness or startup probe
      with either, is refused by the new rule, named by its message; each at 30 is admitted. A
      Deployment whose pods ask for a day gets ReplicaFailure naming the rule, since the namespace key can
      reach pods only through a controller.
   2. `provider_confinement_test`: a provider pod with 31 seconds or a day is refused by the new rule, and
      the provider's own pod with 30 is admitted. The provider's own pods, which set none, are still
      admitted at each isolation level.

## Design Notes

1. The bound is 30 because nothing the provider creates asks for more: `manifests/pod-manifest` and
   `manifests/check-pod-manifest` set no grace period, so the API server gives their pods 30. The provider
   already deletes its check pods with `--grace-period=1`.
2. The API server sets 30 on a pod that names no grace period before admission policies run, so a pod
   without one is checked as 30. The `!has` branch keeps the rule from failing on a pod without the field.
3. A pod's grace period cannot be raised after creation, the room's role cannot create, update or delete
   pods, and the room policy refuses lifecycle hooks, so the rule is checked at pod creation only, like
   the policies' other rules.
4. Each validation sits after the policy's placement or priority rule. The first failed validation names
   the refusal, and no existing refused shape breaks this rule, so their refusals are unchanged.

## Known Limits

1. `revoke!` deletes only the key's RoleBinding and stops no pod, so a pod the key made keeps running
   after a revoke, whatever its grace period. Stopping the room's pods on a revoke, and deleting them with
   a short grace period and confirming they are gone before deleting the namespace, belong to revoke-now,
   tracked in #2912.
2. On 1.30 to 1.32 with OrderedNamespaceDeletion off, a room's teardown can still remove its
   NetworkPolicies while its pods are within their grace period, now at most 30 seconds.
3. Pods created before the policies are reinstalled keep the grace period they were created with.

## Testing Plan

1. Kind, Kubernetes 1.37 (`kindest/node` v1.37.0, podman), at fced50b8f: `room_policy_test` and
   `provider_confinement_test` together, 8 tests and 122 assertions, no failures. They ran once before the
   mutants and once after, which also reinstalled the unmutated policies. The 1.30 cluster had been
   removed, so these admission cases ran on 1.37 only.
2. Kind mutants on 1.37, each reverted byte-identical, 9 of 9 killed (failures in brackets):
   1. G1: the room validation dropped (9).
   2. G2: the provider validation dropped (2).
   3. G3: the room's pod bound below 30 (8).
   4. G4: the provider bound at 31 (1).
   5. G5 and G6: the room's liveness and startup probe clauses dropped (2 each).
   6. G7 and G9: the room and provider rules refusing only 31 (4 and 1).
   7. G8: the room rule exempting the cluster's controller accounts, so only the Deployment case can
      fail (3).
3. Unit: every `agent-environment-kubernetes` and `agent-environment` test namespace, 349 tests and 1669
   assertions, no failures.
4. A fresh reviewer read the diff before the first push. Fixed from its findings: the doc and comments
   said a revoke starts the grace period and that namespace deletion removes NetworkPolicies first on
   every version (both corrected above, with the versions from `kube_features.go`); only 30 and 31 were
   tested, so a rule refusing only 31 survived; no case went through a controller; the 30 and 31 were
   bare numbers; and a probe's own grace period was unbounded. It found no pod the provider creates that
   the rules now refuse, and no other path for the key to a pod with a longer grace period.

## Deployment Plan

Run `install-access!` on each cluster; it applies the policies. From then on, a pod over 30 seconds is
refused. Running pods keep the grace period they were created with.

## Related Issues/PRs

Issue #2511. Revoke-now and teardown order: #2912.

## Checklist

- [x] Kind run and mutants
- [x] Unit tests
- [ ] CI green, Copilot threads resolved, squash-merged
