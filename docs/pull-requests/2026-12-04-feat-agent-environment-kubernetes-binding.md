<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent-environment-kubernetes): bind environment handles to their cluster and profile

## Overview

For issue #2507: the row that binds provider handles to their cluster and to immutable profile
hashes, and its acceptance test that a wrong cluster or profile is rejected before execution or
data movement. An environment UID from the Kubernetes provider now names the cluster the
environment was made on as well as its namespace, and the namespace records a hash of the
provider profile it was made under. A call that reaches another cluster, or runs under changed
settings, is refused before anything is sent into the pod.

API surface class 1: in-process EDN.

## Layer

Adapters: the Kubernetes provider. Base branch: `main`. The agent-environment contract does not
change.

## Motivation

Before this change, a call checked only that the namespace still had the UID recorded at
provision. That left two gaps:

1. A provider whose context now reaches another cluster (a changed kubeconfig, or the cluster
   behind a context name rebuilt) reads the namespace as absent there. Exec was refused, but
   `observe` reported the environment gone and a release reported it deleted, so the controller
   would drop an environment still running on its own cluster.
2. After the operator changes the settings (the image digest, the keep-alive command, or an
   isolation level's RuntimeClass or node selector), exec and file calls kept running in pods
   built under the old settings. Readiness compared only the RuntimeClass.

## Changes in Detail

1. New namespace `handle`:
   1. `environment-uid` and `parts`: an environment UID is `<cluster UID>/<namespace UID>`. The
      cluster UID is the UID of the cluster's `kube-system` namespace.
   2. `profile-hash`: SHA-256 of the image, the keep-alive command, and the isolation level's
      RuntimeClass and node selector, as JSON with sorted keys.
   3. `current-profile?`: whether a namespace records the hash its isolation level has now.
2. `cluster/namespace-identity` reads `kube-system` and the environment's namespace in one call.
   It returns the cluster UID with the namespace's fields, including the profile annotation. A
   read that does not list `kube-system` is an anomaly, never an absent namespace.
3. `provision!` reads the cluster UID first and creates nothing when it cannot. It annotates the
   namespace with `miniforge.ai/profile-hash` and returns the joined UID; `observe` returns the
   joined UID too.
4. Calls on an existing environment:
   1. exec, write-file and read-file: refused with `cluster-mismatch` when the read reached
      another cluster or the UID names none; `target-missing` as before; `profile-changed` when
      the namespace's profile hash is not the one its isolation level has now.
   2. cancel: the same checks without the profile.
   3. observe: `cluster-mismatch` for a UID naming another cluster, never absent; not ready
      under a changed profile.
   4. deprovision: no delete is sent unless a read shows the handle's cluster; applied only when
      a read on that cluster shows the namespace UID gone.
5. Both new refusals are `:conflict` anomalies, which the controller receipts as
   `:outcome/refused`.
6. Below the provider, manifests and file calls take the target as its namespace sees it, with
   `:target/uid` the namespace's own UID.
7. Each operation reads the API server URL its context names (`kubectl config view --minify`, no
   cluster call) and pins every kubectl call of that operation to it with `--server`. When the
   kubeconfig names no server, every call returns `server-unresolved` and nothing is sent.

## Design Notes

The cluster goes into the UID rather than a new field. The controller treats the provider's
environment UID as opaque and only compares it for equality, so every ledger entry, lease and
receipt is bound to its cluster without a contract change. A Kubernetes UID is unique only
within one cluster's lifetime, so the cluster-qualified form is the environment's identity.

The cluster UID is that of `kube-system`, which the API server refuses to delete (observed on
kind: `Forbidden: this namespace may not be deleted`), so it lasts as long as the cluster.
Reading it adds no kubectl call: kubectl lists both names in one read. Observed with kubectl
v1.35.0: with `--ignore-not-found`, a read of `kube-system` and a missing name exits 0 and
prints a List holding only `kube-system`.

The profile covers only what shapes the pod. Timeouts, ceilings and the context are left out,
and so is another isolation level's mapping, so a change to one level does not retire
environments of the other.

Cancel and release skip the profile check: stopping and deleting are how an environment made
under old settings is retired.

Copilot's first review found that each kubectl process re-reads the kubeconfig, so a context
retargeted between the cluster read and the creates could create the environment on one
cluster and return a UID naming another. The `--server` pin closes that: after a retarget,
later calls still go to the first API server, where the new context's CA or credentials fail
them, rather than to another cluster. It pins the endpoint for one operation; it is not a
settings pin across operations. The same review found that a refused delete followed by a read
from another cluster showing the same namespace UID counted as failed; it now needs the
handle's cluster too, so it stays uncertain.

A release reads before it deletes. The delete carries the namespace UID as a precondition, so
on another cluster it could remove nothing, but the read keeps it from being sent at all, and
the outcome is then `failed` (nothing sent) rather than `uncertain`.

Not covered: pinning the provider itself to one cluster in settings. A new acquire goes to the
cluster the configured context reaches, and its handle is bound to that cluster from then on. A
settings pin checked at preflight would be a follow-up if needed.

Environments made before this change have a bare namespace UID, which names no cluster. The
provider refuses every call on them, and their release fails without deleting anything. Delete
such namespaces by hand; they carry the label
`app.kubernetes.io/managed-by=miniforge-agent-environment`.

## Testing Plan

1. `handle_test`: UIDs round-trip, and malformed ones name no cluster; the profile hash ignores
   node-selector key order, call timeouts and the other isolation level, and changes with the
   image, keep-alive, RuntimeClass and node selector; `current-profile?`.
2. `cluster_test`: the one-call read, its arguments, an absent namespace, and a read without
   `kube-system` as an anomaly.
3. `release_test`: no delete is sent when the first read fails or reaches another cluster; a
   confirming read on another cluster is `uncertain`, never applied.
4. `provider_test`: exec, write and read refused on another cluster (including one showing the
   same namespace UID), for a UID naming no cluster, and under a changed or missing profile, with
   no exec sent; cancel still applied under a changed profile; observe never absent on another
   cluster; provision binds the UID, records the profile hash, and creates nothing when the
   cluster UID is unreadable.
5. Component suite: 49 tests, 233 assertions; the kubectl boundary test checks `--server`. The
   `agent-environments` project with all bricks: green.
6. Mutations, each caught by the tests named:
   1. no cluster check in the guard: 7 failures, `test-calls-run-only-on-the-handles-cluster-and-profile`;
   2. no profile check in the guard: 7 failures, same test;
   3. cancel checking the profile: 1 failure, same test;
   4. no cluster check in `observe`: 2 failures, `test-observe-reports-the-labelled-generation-and-unreadable-namespaces`;
   5. `observe` ignoring the profile: 1 failure, `test-ready-only-on-the-namespaces-own-mapped-isolation`;
   6. a release sending its delete without the read: 13 failures across `release_test` and `provider_test`;
   7. `gone?` ignoring the cluster: 1 failure, `test-an-unconfirmed-delete-is-uncertain`;
   8. an unsorted node selector, or the image left out of the hash: 1 failure each,
      `test-the-profile-hash-covers-what-shapes-the-pod`;
   9. provision creating on an unreadable cluster: 2 failures, `test-provision-step-outcomes`;
   10. no `--server` pin: 1 failure, and ignoring an unresolved server: 3 failures, both
       `test-every-call-of-an-operation-reaches-one-api-server`;
   11. the refusal branch ignoring the cluster: 1 failure,
       `test-a-refusal-is-failed-only-while-the-uid-is-seen`.
7. `bb test:kind` on a local kind cluster (kubectl v1.35.0): 8 tests, 59 assertions, no
   namespaces left. The contract
   suite passes with joined UIDs. A new test provisions an environment, then shows that a handle
   naming another cluster is refused for exec, write and observe, and its release fails with the
   environment left in place; that settings with another image are refused for exec and read,
   and report not ready; that no refused call ran; and that a cancel and the cleanup release
   still apply under those settings.
8. clj-kondo and stratum-lint are clean.

## Deployment Plan

Nothing deploys. The component is opt-in. The provider's cluster credentials now need `get` on
the `kube-system` namespace object as well as on its own namespaces; without it every call
fails with `cluster-read-failed` rather than running unchecked. See Design Notes for
environments made before this change.

## Related Issues/PRs

Issue #2507; parent tracker issue #2439.

## Checklist

- [x] Environment UID names its cluster; namespace records its profile hash
- [x] Exec and file calls refused off the handle's cluster or profile, before dispatch
- [x] Observe and release never read another cluster as the environment gone
- [x] Unit tests, 13 mutations and kind tests
- [x] Copilot round 1: one API server per operation; off-cluster reads never confirm a refusal
- [x] Gate 1 and gate 2 reviews before the first push
- [ ] CI green, Copilot threads resolved, squash-merged
