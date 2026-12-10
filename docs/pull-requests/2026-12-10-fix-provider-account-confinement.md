<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent-environment-kubernetes): confine the provider account's pod reads, runtime class and placement

## Overview

Closes #2743. The Kubernetes provider's service account could read every pod in the cluster, and its
pod policy left the runtime class and placement to the token holder. This PR:

1. moves pod access from the cluster-wide role to a role the provider binds to itself in each
   namespace it creates;
2. makes the pod policy check runtime class, node selector and tolerations against a parameter
   the installer derives from the provider's runtime settings, and refuse every other placement
   field;
3. adds `install-access!`, which installs the policies, the parameter and the grant in order.

API surface class: additive (`install-access!` in the component interface; a new provision step,
`:step/pod-access`).

## Layer

Infrastructure adapter: the `agent-environment-kubernetes` component, its RBAC resource and the
kind tests in `projects/agent-environments`. Base branch: `main`.

## Motivation

Before this PR, `provider-rbac.yaml` granted `pods` and `pods/exec` cluster-wide, so a leaked
provider token could read any pod spec, including environment values. The pod policy checked
security fields but not where a pod ran: a token could drop the runtime class, name a node,
tolerate the control-plane taint or set affinity.

## Changes in Detail

1. `provider-rbac.yaml`:
   1. The cluster-wide `miniforge-agent-environment-provider` role loses `pods` and `pods/exec`.
      It gains `create` on `rolebindings` and `bind` on the one role
      `miniforge-agent-environment-provider-pods`, by `resourceNames`. `escalate` is not granted.
   2. The new `miniforge-agent-environment-provider-pods` role holds `pods` get, list, watch,
      create and `pods/exec` get, create: the verbs the provider's kubectl calls use. No
      ClusterRoleBinding names it.
   3. The new `miniforge-agent-environment-provider-rolebindings` policy lets the provider create a
      RoleBinding only in a namespace labelled `app.kubernetes.io/managed-by:
      miniforge-agent-environment`, only to that role, and only for its own service account as the
      one subject. RBAC's bind check alone would still let it bind roles whose rules it already
      holds, such as `system:basic-user`, to anyone.
   4. The pod policy takes a `ConfigMap` parameter
      (`miniforge-agent-environment-provider-placement`, `parameterNotFoundAction: Deny`). The pod's
      `miniforge.ai/isolation` label picks a level. Per level the policy requires: the runtime class
      the parameter names (an empty value means the node default, so the pod must name none); the
      node selector exactly; the tolerations exactly. It also refuses `nodeName`, `affinity`,
      `topologySpreadConstraints` and any scheduler but the default.
   5. Independent of the parameter: every toleration must be exact (operator `Equal`, a named
      key, effect `NoSchedule`, no seconds). The only exceptions are the `not-ready` and
      `unreachable` NoExecute tolerations that DefaultTolerationSeconds adds, which must carry a
      bound. The pod must set `automountServiceAccountToken: false` and use the `default`
      service account.
   6. The container rule now also refuses a gRPC readiness probe, so it matches its message
      (readiness by exec, or by TCP without a host). The rule already refuses any init container.
      Ephemeral containers need no rule: the API server refuses them on create (observed on kind:
      `spec.ephemeralContainers: Forbidden: cannot be set on create`), and the provider has no
      access to `pods/ephemeralcontainers`.
2. `manifests.clj`: `pod-access-manifest`, the RoleBinding.
3. `provider.clj`: provision creates the RoleBinding after the namespace and before the pod; a
   refused or lost binding create stops before the pod.
4. `access.clj` (new): derives the parameter from the settings and each RuntimeClass's own
   scheduling. It runs the install: read classes, apply the policy step, apply the parameter,
   look up all three policies, their bindings and the parameter, then apply the grant step,
   stopping at the first failure.
5. `cluster.clj`: `runtime-class-scheduling` reads a class's node selector and tolerations. An
   admission policy's refusal now counts as a refusal. Its reason is Invalid by default, which
   kubectl prints as `The <kind> "<name>" is invalid: ...` with no `(Invalid)` token, so a refused
   create was reported as uncertain. This applied to pod refusals before this PR too.
6. `interface.clj`: `install-access!`, pinned to the API server the context names, like the provider.

## Design Notes

1. Deletion order. Deleting the namespace deletes the RoleBinding, possibly before the pod ends.
   Deprovision waits on the namespace (the `namespaces` watch stays cluster-wide), not the pod, so
   it needs no pod access afterwards. `observe` during termination may find the pod unreadable,
   which it already reports as not ready.
2. No pod read lists across namespaces: preflight reads the RuntimeClass and nodes, and every pod
   read and wait names the environment's namespace. So pod access is scoped rather than kept
   cluster-wide. One fixed ClusterRole bound per namespace was chosen over a Role per namespace:
   the provider creates one object per environment, and `bind` names one role.
3. One source for placement. The parameter comes from the same `:kubernetes/runtimes` settings the
   provider builds pods from, plus each named RuntimeClass's `scheduling` read at install time. The
   API server's RuntimeClass plugin merges that scheduling into the pod before validation. Because
   every toleration must be exact, the merge only drops duplicates, so the parameter lists the
   settings' and the class's tolerations once each. This was observed on kind: an identical class
   and pod toleration appear once.
4. The node default is explicit: `<level>.runtime-class` is present and empty, and the pod must
   then name no class. A level missing from the parameter refuses the pod.
5. Departure from the review's runtime-class rule: a missing `runtimeClassName` is refused unless
   the parameter names the node default for that level. The shipped defaults run shared-kernel on
   the node default, so refusing every pod without a class would refuse them.
6. Departure on tolerations: the `not-ready` and `unreachable` NoExecute `Exists` tolerations stay
   allowed with a bound in seconds. DefaultTolerationSeconds adds them to every pod, and those
   nodes also carry a NoSchedule taint, so they cannot place a pod.
7. The RoleBinding policy reads the subject's `namespace` field by that name. On Kubernetes 1.37
   (kind), `__namespace__`, the escaped form in the Kubernetes CEL docs, reads as absent, and the
   first kind run refused the provider's own binding until this was changed. Not checked on an
   older server; if one accepts only the escaped form, every binding is refused (fail closed).
8. A RuntimeClass whose own tolerations are not exact (an `Exists`, another effect, seconds) makes
   every pod at that level refused, by the exact-toleration rule. Install succeeds; the refusal
   names the rule.

## Testing Plan

1. Unit tests (`agent-environment-kubernetes`, JVM): 70 tests, 352 assertions, 0 failures at the head. Each commit
   was also tested on its own tree: 65 tests after the first, 67 after the second.
2. Kind: a local kind cluster, Kubernetes v1.37.0, one node, podman. `bb test:kind` at the head: 22 tests,
   142 assertions, 0 failures. Of these, the new `provider-confinement-test` namespace is 5 tests and 46
   assertions. It creates its pods and bindings as the provider account (`--as` its service account) in a
   server dry run, so admission runs and nothing is stored. Rows observed on kind:
   1. The provider's own environments, shared-kernel and dedicated-kernel, provisioned as its account after
      `install-access!`, with a sandbox RuntimeClass whose scheduling adds a node selector and a toleration:
      every step applied and exec ran. The parameter matched the pod after the RuntimeClass merge.
   2. Pod reads as the provider: `get pods -n kube-system` and `get pods -A` forbidden; its own namespace listed.
   3. 19 pod shapes, each refused by the pod policy with the message of the rule it breaks: no isolation label;
      a level the parameter does not name; no runtime class; another runtime class; a runtime class where the
      level names none; another node selector; an `Exists` toleration on a key, and on no key; a `NoExecute`
      toleration; an unbounded `not-ready` toleration; an exact toleration not listed; a listed toleration
      missing; `nodeName`; affinity; a spread constraint; another scheduler; a mounted token; another service
      account; a gRPC readiness probe. The provider's own pod at each level was admitted.
   4. 7 RoleBinding shapes refused by the binding policy: another role (`system:basic-user`); an unmanaged
      namespace; another account in the provider's namespace; an account named `provider` in another
      namespace; a second subject; a group; a user named `provider`. The provider's own binding was admitted.
   5. Parameter deleted: the provider's own pod refused (`no params found`). Installed again: admitted.
   6. The existing `kind-conformance-test` namespace, with the new `:step/pod-access` provision step.
3. Mutants of `provider-rbac.yaml`. Each was installed with `install-access!` on kind and the confinement
   namespace run against it. All 25 were killed, and the unmutated file passed after each run. The row column
   names the row built to hit that check.

   | Check | Refusal row | Mutant |
   | --- | --- | --- |
   | No pod reads elsewhere | `get pods` in `kube-system` and with `-A` | `pods` `list` in the cluster-wide role |
   | Binding only in a managed namespace | an unmanaged namespace | namespace check removed |
   | Binding only to the pod role | another role | `roleRef` name check removed |
   | One subject | a second subject | subject count check removed |
   | Subject is a service account | a user named `provider` | subject kind and `apiGroup` checks removed |
   | Subject named `provider` | another account in the provider's namespace | subject name check removed |
   | Subject in the provider's namespace | an account named `provider` elsewhere | subject namespace check removed |
   | Level named in the parameter | no label; an unnamed level | `placed` validation removed |
   | Runtime class | no runtime class | a missing class accepted |
   | Runtime class | another runtime class | another class accepted |
   | Runtime class | a class where none is named | a class accepted where the node default is named |
   | Node selector exact | another node selector | selector comparison removed |
   | Tolerations exact | an `Exists` toleration on a key | `Exists` allowed |
   | Tolerations exact | a `NoExecute` toleration | `NoExecute` allowed |
   | Tolerations exact | an unbounded `not-ready` toleration | unbounded admission default allowed |
   | Tolerations listed | an exact toleration not listed | unlisted tolerations allowed |
   | Tolerations listed | a listed toleration missing | listed tolerations need not all be on the pod |
   | No `nodeName` | a node name | `nodeName` allowed |
   | No affinity | affinity | affinity allowed |
   | No spread constraints | a spread constraint | spread constraints allowed |
   | Default scheduler | another scheduler | any scheduler allowed |
   | No token mounted | a mounted token | token mount allowed |
   | Default service account | another service account | any service account allowed |
   | Readiness not by gRPC | a gRPC readiness probe | gRPC guard removed |
   | Parameter required | parameter deleted | `parameterNotFoundAction: Allow` |

4. Mutants of the Clojure changes, against the unit tests: 15, all killed. Provider: pod created though the
   binding failed; no binding made. Manifests: subject in the environment's namespace; the cluster-wide role
   bound. Access: class selector not merged; class tolerations dropped; duplicates kept; node default left
   missing; install going on past a failure; lookup skipped; class read failure ignored. Cluster: a policy
   refusal not counted as a refusal; an unreadable class read as absent; selector keys keywordized. Interface:
   settings not checked before install.
5. Covered by unit tests only: provision stopping before the pod when the binding is refused or its answer lost;
   the install stopping at a failed class read or lookup, and refusing invalid settings; a RuntimeClass's
   selector keys read unchanged and an unreadable class reported as an anomaly; kubectl's `is invalid` text
   counted as a refusal (the fixture is the text kind printed).
6. Not run on K3s or EKS. Not observed: RBAC cache lag between the binding and the pod on a multi-server
   cluster; whether a server older than 1.37 needs `__namespace__`.

## Standards Notes

1. New Clojure files carry the Apache header and stratum metadata; no namespace exceeds three
   layers. Failures are data: `install!` returns its steps and the failed call's result, and a
   failed RuntimeClass read is an anomaly.
2. No new catch.
3. Departure: the kind test sleeps a second between polls while a new policy or parameter loads,
   as the existing kind suite does for readiness. The testing standard forbids sleeps; the API
   server gives no event to wait on here.

## Deployment Plan

1. Install with `install-access!` instead of the two `kubectl apply` steps, with the settings the
   provider runs under, as an account that may create cluster roles and admission policies. There
   is no command for it yet; call it from a REPL on the component. Install again after changing the
   runtime settings or a RuntimeClass's scheduling.
2. Upgrade order. The grant step replaces the cluster-wide role's rules, so a provider without this
   PR loses pod access once it runs. A provider with this PR against the earlier install cannot
   create its RoleBinding, and provision fails before the pod. Deploy both together.
3. Not run on K3s or EKS. The RoleBinding's effect on the next request (an API server whose RBAC
   cache has not seen it yet) was not observed on single-server kind; on a multi-server cluster a
   pod create right after the binding could be refused, which fails the acquire.

## Related Issues/PRs

1. Closes #2743.
2. PR #2672 (merged): the native harness and the two-step install this replaces.

## Checklist

- [x] Unit tests for the manifests, the binding order and the parameter derivation
- [x] Kind rows run as the provider account
- [ ] Copilot review addressed
