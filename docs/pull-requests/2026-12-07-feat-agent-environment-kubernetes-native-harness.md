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
      a RuntimeClass mapping). A map setting merges entry by entry, so a file mapping only the
      dedicated kernel keeps the default shared-kernel runtime. The named context and kubeconfig go
      on after that file, so a context in it cannot send the run to another cluster.
   3. Neither, or both: no target, and the suite fails.
   4. The checks are `local-kind` and `named-native`, which take the kubeconfig reader as an argument,
      so the suite tests every refusal without a cluster. Each returns the settings and the endpoint
      it checked: the API server and, when the kubeconfig names one, its TLS hostname.
   5. `pinned-run` sends every call to that checked server and TLS hostname, or with no hostname
      when the checked endpoint had none. The provider re-reads the kubeconfig at the start of each
      operation, so without it a file retargeted between tests could move a later provision to
      another cluster. The TLS hostname came in with #2709, folded into this PR: a private cluster
      reached through a forwarded address needs the certificate's hostname next to `--server`, which
      the provider passes since #2708.
2. The kind test namespace uses that target, choosing it once at load, and builds every provider on
   `pinned-run`; the dedicated-kernel stand-in is now a RuntimeClass name
   no cluster installs (`kata` may exist on a native cluster). The service test takes the target's
   image. A new test runs only when the settings map the dedicated kernel to a RuntimeClass: preflight
   passes and every acquire step, including placement on that class, is applied.
3. `bb test:native`: the same runner as `bb test:kind`.
4. `provider-rbac.yaml` (component resources): a namespace, a service account, a ClusterRole and
   binding with the verbs the provider's kubectl calls need, and a ValidatingAdmissionPolicy and
   binding for that account. The policy allows pod creates, exec and namespace deletes only in
   namespaces labelled `app.kubernetes.io/managed-by=miniforge-agent-environment`, and namespace
   creates only with that label and `pod-security.kubernetes.io/enforce=restricted`. Pod creates
   also need the namespace to enforce restricted. Both checks require
   `pod-security.kubernetes.io/enforce-version=latest`: an absent version takes the cluster's
   configured default, which may be older, and restricted as of v1.21 did not yet require dropping
   capabilities. A second policy, `miniforge-agent-environment-provider-pods`, checks each pod the
   account creates against the shape the provider builds: no host namespace, only emptyDir volumes,
   no init containers, a non-root pod under the `RuntimeDefault` seccomp profile, with no SELinux,
   AppArmor, sysctl or Windows options, at priority 0 or below, and containers that drop `ALL`,
   add no capability, set
   `allowPrivilegeEscalation: false`, bind no host port, set no other security option, and carry
   no probe or hook but a readiness probe by exec or by TCP without a host. It
   matches pod creation only, so its expressions type-check against the Pod schema alone. Each
   object carries `miniforge.ai/install-step`: `policy` (the namespace, account, both policies and
   their bindings) or `grant` (the ClusterRole and its binding).
5. `manifests/namespace-manifest`: every environment namespace carries
   `pod-security.kubernetes.io/enforce=restricted` and `enforce-version=latest`, which the provider's
   pods already meet, so a pod made there with host access or privilege is refused.

## Design Notes

The server match is the operator's statement of which cluster the run may change; a context name
alone says nothing about where it points. The guard reads only the named kubeconfig file, so the
default kubeconfig is never used.

RBAC cannot scope rules by namespace label, and the provider creates its namespaces, so the
ClusterRole alone would let the account exec into any pod and delete any namespace. An automated
security review flagged that. The admission policy closes it for every write and exec: the account
can act only in namespaces labelled as the provider's, it cannot relabel a namespace (no update or
patch), and it makes pods only where the current restricted pod security standard is enforced, so
a stolen token cannot start a privileged pod. Pod Security can exempt a RuntimeClass, a user or a
namespace in the API server's admission configuration, which the install cannot read, and a token
that selects an exempt RuntimeClass would get past the namespace labels. So the second policy checks
the pod itself; it enforces the host-access parts of the restricted standard whatever Pod Security
exempts. It also refuses a pod above priority 0: `system-node-critical` is usable in any
namespace, so a token could otherwise evict other workloads. A class that never preempts is
refused too, since its pods still schedule first and are evicted last under node pressure. A
cluster whose default PriorityClass is positive refuses the provider's pods until that default is
0 or below. A pod at priority 0 can still preempt pods of negative priority, as every pod without
a class can; negative classes exist to be preempted. Setting `preemptionPolicy: Never` on the
provider's pods is not possible without shipping a PriorityClass: the API server refuses the field
on a pod whose class does not set it, which a server dry run confirmed. The kubelet sends probes and hooks from the
node, so a probe or hook `host` could
reach node-local services; the policy allows only the readiness probe the provider builds. The
namespace check reads the namespace, not the provider's
manifest, so it also covers a namespace made before the policy with the ownership label alone. Exec
needs only ownership, so environments in such a namespace can still be cancelled. `pods/exec` has `get` and `create`:
kubectl exec over WebSockets
is a GET, and newer API servers also require `create`. ValidatingAdmissionPolicy needs Kubernetes
1.30 or later.

Not covered: reads. The account can get, list and watch pods in every namespace, which shows other
workloads' pod specs, environment variables included. Confining reads needs a RoleBinding per
environment namespace, made by the provider; that is a follow-up.

## Testing Plan

1. Selection tests in the suite: a kind run needs a `kind-*` context, a named file and a loopback
   server; a native run needs a context, a named file and the exact named server; a settings file
   cannot change the context or kubeconfig; every call goes to the checked server; naming both a
   kind and a native cluster selects neither, though each would pass its own check; a settings file
   mapping one runtime keeps the default shared-kernel one; the endpoint read keeps the TLS hostname
   and refuses a failed or empty read. Nineteen mutations of `cluster-target` (each guard removed,
   the both-named guard dropped from either target, the merge order reversed, the settings merged
   shallowly, the wrong server returned, the environment or reader ignored, the server or TLS pin
   dropped, the read's exit code or hostname ignored) each failed at least one of them.
2. `bb test:native` against the local kind cluster through a token for the service account in
   `provider-rbac.yaml`, installed in the two steps, with the policy active, and a settings file
   mapping only the dedicated kernel to a RuntimeClass backed by runc (made for the run): 17 tests,
   100 assertions, no namespaces left. The mapped-dedicated-kernel test ran, and the shared-kernel
   tests passed with the file applied. `bb test:kind` on the same cluster: 17 tests, 96
   assertions.
3. The policy, probed as that account on kind (Kubernetes v1.37.0), denied exec into a `kube-system`
   pod, creating an unlabelled namespace, creating a labelled namespace without the pod security
   label, deleting a namespace it does not own, and creating a pod in one. It also denied, as server
   dry runs: a namespace pinned to `enforce-version=v1.21`; a pod in an owned namespace without the
   restricted label; and a pod in an owned namespace pinned to v1.21 that keeps the default
   capabilities, which Pod Security alone admits at v1.21; and a namespace with no version label. It
   allowed a namespace with `enforce-version=latest`.
4. The pod policy on the same kind cluster: both policies report no type-check warnings. A copy
   bound to a namespace where Pod Security enforces nothing (so only the copy could refuse), probed
   with server dry runs, allowed a pod shaped like the provider's (a workload and a service
   container with a TCP readiness probe) and the same pod with an exec readiness probe, and
   refused 25 variants: host network, host PID, a
   hostPath volume, a secret volume, an AppArmor `unconfined` annotation, no `runAsNonRoot`, an
   `Unconfined` seccomp profile, pod sysctls, a privileged container, privilege escalation, an
   added capability, no dropped capabilities, a host port, a container `runAsUser: 0`, a container
   seccomp override, an init container, a service container with no security context, a readiness
   probe with a TCP host, an HTTP readiness probe with and without a host, a liveness probe, a
   startup probe, a `preStop` hook with a host, a `postStart` exec hook, and
   `system-node-critical`. An `Unmasked` procMount is refused by API validation first.
   `bb test:native` as the provider account then ran with both policies active, with the same
   settings file: 17 tests, 100 assertions, no namespaces left.
5. The priority rule, as the provider account against the installed policies in a namespace labelled
   as the provider's (server dry runs): a pod naming no class was allowed; `system-node-critical`,
   a preempting class of value 1000 and a class of value 1000 with `preemptionPolicy: Never` were
   refused, as was a pod naming no class once the non-preempting class was the default.
6. `manifests_test`: the namespace carries the restricted label and the `latest` version.
7. `bb test:native` on a K3s cluster: pending, run on that machine.
8. clj-kondo and stratum-lint are clean.

## Standards Notes

`tasks/test_runner.clj` prints its progress lines as raw English, as every bb task here does; no task
uses a message catalog yet. This PR rewords three of those lines and adds none.

## Deployment Plan

Nothing deploys. The suite stays out of CI.

To install the access manifest, run the commands in its header: the `policy` step, then a lookup
of both ValidatingAdmissionPolicies and their bindings by name, then the `grant` step, joined with `&&`
so the grant runs only if both succeed. `kubectl apply` goes on past an object it cannot create
(checked on kind: objects on both sides of an unmappable kind were created, exit 1), so one apply on
a cluster before 1.30 would bind the role with nothing confining it. The header's commands, run as
written on kind, created all eight objects on a fresh install in zsh (a renamed copy, then deleted)
and re-applied over it in bash. Before the pod policy was added, from a copy whose policy names an
unserved API version, they stopped at the policy step and created no grant, in both shells. A lookup of
the whole file by label (`kubectl get -f … -l`) is no check: it fetches every object in the file
before filtering, so it fails on a fresh install where the grant does not exist yet.

The lookup shows that the objects exist, not that the API server enforces them, so the header adds a
check after the install: a server-side dry run of a namespace create as the account must be refused
by the policy. On kind it was refused with the policy's message, and nothing was created; on a
renamed copy installed without the policy binding (then deleted), the same dry run was admitted.

Enforcement of both policies has been shown on kind only. The account's delete and exec rights are safe
only where the API server enforces them, so before an operator uses the provider on another cluster,
run `bb test:native` there with the provider's token. The K3s run (Testing Plan item 7) is pending.

## Related Issues/PRs

Issue #2507; parent tracker issue #2439; builds on #2666; includes #2709 (TLS hostname pin), which
needs the provider flag from #2708.

## Checklist

- [x] Native target named by its API server; kind guard unchanged
- [x] Least-privilege RBAC and an admission policy confining writes and exec, exercised on kind
- [x] Environment namespaces enforce the restricted pod security standard
- [ ] K3s run
- [ ] Gate 1 and gate 2 reviews before the first push
- [ ] CI green, Copilot threads resolved, squash-merged
