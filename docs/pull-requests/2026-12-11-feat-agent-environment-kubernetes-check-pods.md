<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent-environment-kubernetes): reserve a label for readiness check pods

## Overview

For issue #2511, PR 3b, first of two parts: the Kubernetes provider gains the shape of a pod that runs
one readiness check apart from the workload, and reserves the label such a pod carries. The readiness
reading leaves labelled pods out, and a new admission policy lets only the provider create a pod with
that label or add the label to a pod.

The provider's pods, the workload pod and a check pod, now also name their Namespace as controller, so
no ReplicaSet or other controller whose selector matches their labels adopts them.

Nothing in this PR creates a check pod. The second part, stacked on this one, runs HTTP checks in them.
Until it lands, the observation drop changes nothing: no pod in an environment namespace carries the
label, and admission refuses it to anyone but the provider.

API surface class 1: in-process EDN. Cluster access: one new ValidatingAdmissionPolicy with its binding,
and `delete` on pods in the pod access role the provider binds in each namespace it creates.

## Layer

Adapter: `agent-environment-kubernetes`, and its kind test in the `agent-environments` project. Both are
opt-in. Base branch: `main`.

## Motivation

An HTTP check cannot run in the workload container: that would need an HTTP client in the requester's
image, and the workload could interfere with it. The approved design runs each HTTP check in a pod of its
own, from a pinned image, in the environment's namespace.

The readiness reading counts every pod no controller owns as a workload, and a pod that ended `Failed` is
not ready. Two judge calls can run at once on one lease (`admitted!` does not refuse a second), so one
call's check pod can show up in the other call's reading. A check pod must therefore never count as
evidence. Leaving out pods by a label is safe only if no other pod can carry that label; otherwise a
workload could hide from the judge behind it. PR 4 gives the application's deploy tool a key to the
namespace, so pods other than the provider's will exist there.

## Changes in Detail

1. Settings, both required and checked by the settings schema, with defaults in `provider.edn`:
   1. `:kubernetes/check-image`, a pinned image. The default is busybox 1.36.1 by digest, the same
      image as the default `:kubernetes/image`;
   2. `:kubernetes/check-limits`, the check pod's requests and limits: 100 millicores, 32 MiB of
      memory and 16 MiB of ephemeral storage by default. Check pods count against the namespace's
      quota.
2. `manifests`:
   1. `check-label`, `miniforge.ai/readiness-check`; `check-pod-prefix`, `check-`; and
      `check-container-name`, `check`;
   2. `check-readiness-gate`, `miniforge.ai/serves-traffic`, a pod condition nothing sets;
   3. `check-pod-manifest`: a pod that runs one argv on one image to its end. It carries only the labels
      admission needs, its isolation level and the check label, never the workload's labels or the
      provider's `app.kubernetes.io/managed-by`, so no Service that selects either matches it. Its
      readiness gate names `check-readiness-gate`, so it is never Ready and never a ready endpoint of a
      Service that does match it. Its namespace owns and controls it. It has `restartPolicy: Never`, no service
      account token, no service links, and an `activeDeadlineSeconds` the caller gives. It runs as 65534
      on a read-only root with every capability dropped and an emptyDir at /tmp, with the check limits
      as both requests and limits, on the RuntimeClass, node selector and tolerations of the namespace's
      isolation level;
   4. `namespace-owner`, the owner reference on the workload pod and on a check pod, now sets
      `controller: true`. `blockOwnerDeletion` stays unset.
3. `observation`: a pod with no controller owner that carries the check label with the value `true` is
   left out of the observed state. A pod a controller owns still counts under its controller, label or
   not. `objects/controlled?` no longer counts a Namespace as a controller, so the provider's workload
   pod is still read as a standalone workload, and its check pod is still left out.
4. `provider-rbac.yaml`:
   1. the new policy `miniforge-agent-environment-check-pods` and its binding, with `Deny` and
      `failurePolicy: Fail`. In namespaces labelled as the provider's, for a pod CREATE or UPDATE by
      any account other than the provider's, it refuses a pod that carries the check label, unless the
      request is an UPDATE of a pod that already carried it. The probe account is not exempt;
   2. the pod access role gains `delete` on pods. The second part deletes each check pod once its check
      ends;
   3. the header comments list the new policy in the install's `kubectl get` and describe its probe.
5. `access`: `policies` names the new policy, so the install's `policy-found` step requires it and its
   binding before the grant.
6. `enforcement`: the probe account also asks, by server-side dry run, for a check pod as the provider
   would make one, with no owner. The check-pod policy must refuse it. The pod policy's parameter probe
   stays the last request. The check now makes three rounds of five dry runs. The probe is placed at the
   first isolation level whose pods admission can place: one on the node default, or on a RuntimeClass
   the install's class read found. RuntimeClass admission refuses a pod naming a class that is not
   installed before any policy runs, and the install accepts a configured class that is not installed
   yet, so a probe at such a level would fail the check. With no level that can be placed it takes the
   first, and the check fails. `failure` and `requests` take the class read for this. The other probes
   name no RuntimeClass.
7. Tests:
   1. `manifests_test`: the check pod's labels, readiness gate, name, owner, deadline, placement,
      security, volumes and limits; the workload pod and a check pod each name their Namespace as
      controller;
   2. `observation_test`: a labelled pod with no controller is left out; a pod labelled `false` is
      read; a labelled pod a StatefulSet controls still counts; with a Namespace as controller, a pod
      is still read alone and a check pod still left out;
   3. `enforcement_test`: the check-pod probe is labelled, placed for the first isolation level and has
      no owner; with the dedicated kernel's class not installed it goes to the shared kernel on the
      node default; with no level that can be placed it takes the first; the check passes after three
      rounds of five; the test fixture's runner refuses a labelled pod in the check-pod policy's words;
   4. `settings_test`: a missing or bad check image or check limits fails with `invalid-settings`
      naming the key;
   5. `access_test`: every ValidatingAdmissionPolicy in `provider-rbac.yaml` is in `policies`, with a
      binding of the same name; an install whose dedicated-kernel class is not installed, on a runner
      that refuses a pod naming that class as RuntimeClass admission does, completes with the check-pod
      probe on the node default; with the class installed the probe names it;
   6. kind, `provider_confinement_test`: see the testing plan.

## Design Notes

The policy matches CREATE and UPDATE. CREATE alone would let any account add the label to a running pod
with `kubectl label`, and that pod would then drop out of the reading. An UPDATE of a pod that already
carried the label is allowed, so the garbage collector and other controllers can still update a check
pod. Removing the label is allowed; adding it back is refused. The kubelet writes pod status through the
`pods/status` subresource, which the policy does not match.

A controller whose pod template carries the label gets each pod create refused, since the controller's
account is not the provider's. Its `FailedCreate` events are refusals the reading already reports, so
the verdict is `policy-refused`, and the workload is not hidden.

The probe account is not exempt so the enforcement check can show the refusal on every install, as it
does for the other three policies. Its probe is a check pod that the pod policy admits, so only the
check-pod policy can refuse it.

A check pod is kept out of Services in two ways. It carries none of the workload's labels and not the
provider's `managed-by`, which neither admission nor the provider reads on a pod. And its readiness gate
names a condition nothing sets, so the pod is never Ready, and the EndpointSlice controller lists it as
not ready in any Service whose selector matches it. A readiness probe that never passes, such as an exec
of `false`, would do the same, but it runs a process in the pod every period and needs `false` in the
image. The 3c check images are the requester's, and may lack it. A gate needs nothing from the image and
runs nothing. The readiness reading already drops check pods, so an unready check pod changes no verdict.

A pod whose owner reference is not marked as controller can be adopted. A ReplicaSet, Job or other
controller in the namespace whose selector matches the pod's labels takes it as its own, and a
ReplicaSet with too many replicas deletes it. PR 4 gives the application's deploy tool a key to the
namespace, and that tool can create such controllers, for example one selecting
`miniforge.ai/isolation`. The controllers adopt only a pod with no controller reference. So the
provider's pods now name their Namespace as controller. No controller acts for a Namespace, so this
changes nothing else: garbage collection removes the pod with its namespace as before.

`blockOwnerDeletion` stays unset. With the `OwnerReferencesPermissionEnforcement` admission plugin, a
create that sets owner references needs `delete` on the object, which the provider has on pods, and
`controller` needs nothing more. `blockOwnerDeletion: true` would also need `update` on
`namespaces/finalizers`, which the provider does not have, and nothing here needs it.

The verdict stays advisory to the agent, as in PR 3a. The label and the policy keep a pod from hiding
from the judge; they are not a security boundary for anything that gates work.

## Known Limits

1. A cluster whose provider access was installed before this PR has no check-pod policy until
   `install-access!` runs again, but the reading already leaves labelled pods out. Until then any
   account that can create pods in an environment namespace could hide one from the judge. Today only
   the provider creates pods there. Re-run the install before PR 4 gives a deploy tool that access.
2. The provider's own account is trusted: it may label any pod in its namespaces.
3. A workload pod created before this PR has no controller reference until its environment is
   provisioned again, so a matching controller can still adopt it.
4. A Service with `publishNotReadyAddresses: true` lists its pods as ready whatever their readiness, so
   one whose selector matches only a check pod's labels (its isolation level and the check label) would
   route to it. The workload's Services select the workload's labels, which a check pod does not carry.

## Testing Plan

1. Unit tests (`clojure -M:dev:test`) for the component: 108 tests, 557 assertions, no failures.
   `clj-kondo` and the stratum lint are clean.
2. Unit mutants, each reverted byte-identical: 25 of 25 killed. Sixteen ran on the first push. They
   dropped the observation filter, read any label value as a check pod, dropped labelled pods from
   controllers too, dropped the check-pod probe or moved it after the parameter probe, kept the
   probe's owner, probed the last
   isolation level, dropped `enableServiceLinks: false`, the label value, the placement, the requests,
   the /tmp mount or the token setting, left the policy out of `policies`, and made the check image
   optional or the check limits any map. Six more ran on the review fixes. They placed the probe
   ignoring the class read, treated the node default as unplaceable, took the first level, dropped
   the fallback, passed the install's check an empty class read, and dropped the readiness gate. Three
   ran on the controller reference: the flag dropped, a Namespace counted as a controller, and any
   owner counted as one. The last survived until `observation_test` gained a pod whose owner is not
   marked as controller.
3. Cluster, on the kind cluster used for PR 3a (Podman, arm64, Kubernetes 1.37): `bb test:kind` ran
   26 tests with 187 assertions and no failures, in 965 s at the first push and in 970 s at the review
   fixes. `provider_confinement_test` installs the
   access from this branch's `provider-rbac.yaml`, which runs the enforcement check with the new probe,
   then provisions one environment per isolation level as the provider's account. Its new test, against
   the dedicated-kernel environment:
   1. the provider's own check pod, by server-side dry run as the provider's account, is admitted by
      every policy, the pod policy included;
   2. the same pod from an administrator, and as the ReplicaSet controller's account (the account a
      Deployment's pods are created as), is refused by the check-pod policy;
   3. an administrator creates the pod without the label, then `kubectl label` adding it is refused;
   4. the provider creates the labelled pod, then an administrator's `kubectl annotate` on it is
      admitted;
   5. a further test, `test-no-other-controller-adopts-the-providers-pods`, creates a check pod as the
      provider and an administrator's pod whose Namespace owns it but is not its controller. It then
      creates a ReplicaSet of 0 replicas selecting `miniforge.ai/isolation=dedicated-kernel`. The
      ReplicaSet adopted the administrator's pod, which is the control. The workload pod and the check
      pod kept their owner references, each with the Namespace as controller. With the real code the
      namespace ran 7 tests with 62 assertions and no failures. With `controller: true` removed from
      `namespace-owner`, the ReplicaSet adopted both of the provider's pods and the test failed twice.

   Three mutants of the policy in `provider-rbac.yaml`, each run through that test namespace on the
   cluster and reverted byte-identical, each failed it: matching CREATE only (the label patch was
   admitted), no exception for an UPDATE of a labelled pod (the annotate was refused), and no exemption
   for the provider (its own check pod was refused). With the real policy the namespace ran 6 tests
   with 54 assertions and no failures, and left the policy installed.
4. The readiness gate, on the same cluster, by hand: an administrator's two nginx pods behind one
   Service, one with the gate and one without. The gated pod's container was ready and the pod was not
   (`Ready=False`); the Service's EndpointSlice listed it with `ready: false` and `serving: false`.
   Twenty requests through the Service from a third pod all reached the ungated pod. The namespace was
   then deleted. The provider's own check pod, gate included, is admitted by every policy in the
   confinement test above.

## Deployment Plan

Nothing deploys. On a cluster where the provider's access is already installed, run `install-access!`
again: it applies the new policy and the `delete` grant from `provider-rbac.yaml`, and its enforcement
check shows the policy refusing the probe.

## Related Issues/PRs

Issue #2511; parent tracker issue #2439. Builds on #2809 (PR 3a). Next: HTTP checks in check pods,
stacked on this PR; then the cluster tests for HTTP checks; then TCP checks moved onto the check pod.

Follow-up, its own question: two judge calls can run at once on one lease, because `admitted!` does not
refuse a second. Whether judge calls on a lease should be serialized is not decided here; this PR only
keeps one call's check pod out of another call's reading.

## Checklist

- [x] Check pod manifest, check image and check limits in config
- [x] Check pods left out of the readiness reading
- [x] Admission keeps the check label to the provider, shown on a kind cluster
- [x] Gate 1 and gate 2 reviews before the first push
- [ ] CI green, Copilot threads resolved, squash-merged
