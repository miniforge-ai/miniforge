<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent-environment-kubernetes): native cluster runs and a confined provider account

## Overview

For issue #2507, acceptance row 1: real native acquire, exec, copy, inspect and release tests. The
cluster suite under `projects/agent-environments/kind` ran only on a local kind cluster, and its guard
refused any other cluster by design. `bb test:native` runs the same suite against a native cluster the
operator names by its API server, through a service account limited to what the provider calls and
confined by an admission policy to the namespaces the provider owns.

API surface class 1: in-process EDN (test harness only).

## Layer

Adapters: test harness, the provider's access manifest, and one namespace label. Base branch:
`main`; builds on #2666, merged.

## Motivation

Kind runs every node as a container on one machine, so it cannot show how the provider behaves on a
real cluster's runtime, networking and admission, or with a sandboxed RuntimeClass. The pilot needs
runs on such clusters, and a guard that still never reaches a cluster nobody named.

## Changes in Detail

1. `cluster-target` (new, beside the tests): picks the target from the environment.
   1. Local kind, as before: `MINIFORGE_KIND_CONTEXT` (`kind-*`) and `MINIFORGE_KIND_KUBECONFIG`, with
      the API server on loopback.
   2. Native: `MINIFORGE_NATIVE_CONTEXT`, `MINIFORGE_NATIVE_KUBECONFIG`, and `MINIFORGE_NATIVE_SERVER`,
      which must equal the server the kubeconfig names for the context. `MINIFORGE_NATIVE_SETTINGS`
      optionally names an EDN file of provider settings merged over the defaults (a mirrored image,
      a RuntimeClass mapping). The named context and kubeconfig go on after that file, so a context
      in it cannot send the run to another cluster.
   3. Neither, or both: no target, and the suite fails.
   4. The checks are `local-kind` and `named-native`, which take the kubeconfig reader as an argument,
      so the suite tests every refusal without a cluster.
2. The kind test namespace uses that target; the dedicated-kernel stand-in is now a RuntimeClass name
   no cluster installs (`kata` may exist on a native cluster). The service test takes the target's
   image. A new test runs only when the settings map the dedicated kernel to a RuntimeClass: preflight
   passes and every acquire step, including placement on that class, is applied.
3. `bb test:native`: the same runner as `bb test:kind`.
4. `provider-rbac.yaml` (component resources): a namespace, a service account, a ClusterRole and
   binding with the verbs the provider's kubectl calls need, and a ValidatingAdmissionPolicy and
   binding for that account. The policy allows pod creates, exec and namespace deletes only in
   namespaces labelled `app.kubernetes.io/managed-by=miniforge-agent-environment`, and namespace
   creates only with that label and `pod-security.kubernetes.io/enforce=restricted`.
5. `manifests/namespace-manifest`: every environment namespace carries
   `pod-security.kubernetes.io/enforce=restricted`, which the provider's pods already meet, so a pod
   made there with host access or privilege is refused.

## Design Notes

The server match is the operator's statement of which cluster the run may change; a context name
alone says nothing about where it points. The guard reads only the named kubeconfig file, so the
default kubeconfig is never used.

RBAC cannot scope rules by namespace label, and the provider creates its namespaces, so the
ClusterRole alone would let the account exec into any pod and delete any namespace. An automated
security review flagged that. The admission policy closes it for every write and exec: the account
can act only in namespaces labelled as the provider's, it cannot relabel a namespace (no update or
patch), and every namespace it makes enforces the restricted pod security standard, so a stolen
token cannot start a privileged pod. `pods/exec` has `get` and `create`: kubectl exec over WebSockets
is a GET, and newer API servers also require `create`. ValidatingAdmissionPolicy needs Kubernetes
1.30 or later.

Not covered: reads. The account can get, list and watch pods in every namespace, which shows other
workloads' pod specs, environment variables included. Confining reads needs a RoleBinding per
environment namespace, made by the provider; that is a follow-up.

## Testing Plan

1. Selection tests in the suite: a kind run needs a `kind-*` context, a named file and a loopback
   server; a native run needs a context, a named file and the exact named server; a settings file
   cannot change the context or kubeconfig. Eight mutations of `cluster-target` (each guard removed,
   the merge order reversed) each failed at least one of them.
2. `bb test:native` against the local kind cluster through a token for the service account in
   `provider-rbac.yaml`, with the policy active: 10 tests, 71 assertions, no namespaces left. The
   mapped-dedicated-kernel test ran nothing: kind maps no such class.
3. The policy, probed as that account on kind (Kubernetes v1.37.0), denied exec into a `kube-system`
   pod, creating an unlabelled namespace, creating a labelled namespace without the pod security
   label, deleting a namespace it does not own, and creating a pod in one.
4. `manifests_test`: the namespace carries the restricted label.
5. `bb test:native` on a K3s cluster: pending, run on that machine.
6. clj-kondo and stratum-lint are clean.

## Standards Notes

`tasks/test_runner.clj` prints its progress lines as raw English, as every bb task here does; no task
uses a message catalog yet. This PR rewords three of those lines and adds none.

## Deployment Plan

Nothing deploys. The suite stays out of CI.

## Related Issues/PRs

Issue #2507; parent tracker issue #2439; builds on #2666.

## Checklist

- [x] Native target named by its API server; kind guard unchanged
- [x] Least-privilege RBAC and an admission policy confining writes and exec, exercised on kind
- [x] Environment namespaces enforce the restricted pod security standard
- [ ] K3s run
- [ ] Gate 1 and gate 2 reviews before the first push
- [ ] CI green, Copilot threads resolved, squash-merged
