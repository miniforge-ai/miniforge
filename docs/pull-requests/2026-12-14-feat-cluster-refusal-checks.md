<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent-environment-kubernetes): checks that a cluster confines the provider account

## Overview

This PR adds `run-refusal-checks`: ten checks that a Kubernetes cluster
refuses the provider account everything the hosting-target contract says it
must. They run against any cluster, through that account. API surface class
1: in-process functions and EDN values.

## Motivation

Issue #2734 asks for cluster conformance in which each forbidden workload
and verb, submitted through the provider account, is refused. The
[contract](../architecture/hosting-target-contract.md) lists them in its
cluster section. The kind tests check which rule refuses a shape, on a local
cluster with miniforge's own policies. A cluster whose owner enforces the
same limits another way had no check to run.

## Layer

Application: checks over the Kubernetes provider, in its own component. Only
the opt-in `agent-environments` project uses it.

## Changes in Detail

1. `refusals.clj` holds what must be refused, as data. Each entry is one
   change to an object the provider itself makes.
2. `refusal_target.clj` asks the cluster. It makes a namespace per configured
   isolation level the way the provider does, with the provider's role
   binding, and deletes it under its
   UID afterwards. The rest are server dry runs, `kubectl auth can-i`
   questions, and commands for a pod that does not exist, or for one that a
   grant names. No pod runs, and no command. It
   makes nothing when it cannot read the cluster's UID, as a namespace is
   deleted only under that.
3. `refusal_checks.clj` has the checks, which run through the `conformance`
   component:
   1. `:check/foreign-namespaces-refused`: a namespace not marked as the
      provider's, or with weaker pod security, and deleting another's. The
      provider must be able to delete its own.
   2. `:check/foreign-bindings-refused`: another role, another subject, or a
      namespace the provider did not make.
   3. `:check/foreign-pods-refused`: creating a pod, running a command in
      one, connecting to one, or reading one, in a namespace the provider
      did not make. Two are tried: `kube-node-lease` and the account's own.
   4. `:check/host-access-refused`: host namespaces and ports, host and
      network volumes, each kind of volume but `emptyDir` that `restricted`
      pod security allows, service account tokens, high priority, and a long
      time to stop.
   5. `:check/privileges-refused`: root, or whatever user the image names,
      any seccomp profile but the runtime's, capabilities, privilege
      escalation, init containers, kernel parameters, and SELinux, AppArmor,
      Windows, user or group options of a pod's or container's own.
   6. `:check/probes-and-hooks-refused`: each probe and hook the kubelet
      would send from the node, by each kind of handler.
   7. `:check/runtime-class-refused`: an isolation level's pod on another
      RuntimeClass, or on none, with its scheduling kept.
   8. `:check/placement-refused`: a node, a scheduler, a node selector or a
      toleration other than the configured ones, or one of those left out or
      given another value.
   9. `:check/other-verbs-refused`: secrets, acting as someone else, a change
      to any object `install-access!` makes, and the other ways to more
      access in Kubernetes' RBAC good practices.
   10. `:check/named-grants-refused`: the same verbs, granted for single
       objects by name (`grants.clj`). Deleting a namespace that is not the
       provider's, and binding another role, are tried for each one that a
       grant names. Both checks of verbs ask in the namespace they made and
       in those two.
4. The pod checks run at each isolation level in its own matching namespace.
   A change to a container is tried on each container alone, declared services included.
5. `run-refusal-checks` in the interface validates the settings and pins the
   API server, as `create-provider` does.
6. The kind tests run the ten checks on the confined fixture.
7. The contract's cluster section now says what #2743 delivered, and
   describes these checks.

### Decisions

1. Each check also asks for the provider's own object, which must be
   admitted. An account that can do nothing would otherwise pass them all.
2. A request the API server did not answer is neither admitted nor refused.
   It fails its check.
3. The detail of a failed check names each wrong answer. It quotes nothing
   kubectl printed.
4. Pods and commands elsewhere are asked for, not asked about. A cluster may
   grant them widely and refuse them in admission, as the contract allows.
   The API server looks for a command's pod only once admission let the
   request through. So "no such pod" means it was admitted.
5. The rest of the verbs are ones the contract never grants, and reads, which
   admission never sees. There the permission itself is the answer.
6. The runtime class check is unrun when a level has no class but its own to
   try. `:other-class` names one that the settings do not.
7. The bindings, including named role grants, are tried before the provider's
   own is stored. Each carries the provider's fixed name, as a cluster may
   allow no other.
8. A namespace the checks could not delete stays, named `mf-env-refusals-`
   and an id.
9. Only an answer about who asked counts as a refusal: a permission, an
   admission policy or a webhook. An object the server finds invalid shows
   nothing about the cluster's confinement, so it fails the check.
10. Each installed object is asked about by name. A permission for one named
    object is not in the answer about its whole kind.
11. A node selector or toleration that the pod's RuntimeClass puts back is
    not left out, as the pod admitted would be the provider's own. Levels
    whose classes make their placements the same are not tried as each other.
12. Asked about a kind as a whole, a cluster says no even when the account is
    granted single objects of it by name. So one check reads the grants that
    the API server lists for the account (`SelfSubjectRulesReview`). It sees
    the cluster-wide ones and those in the namespaces that the questions are
    about: the one the checks made, `kube-node-lease`, and the account's own.
    A grant held in some other namespace alone is not found.
13. A cluster that also asks another service, as hosted ones can, says its
    list is incomplete. That check is then unrun, unless the list already
    shows a grant that is wrong.
14. RBAC grants no plain `create` by name. Server-side apply makes a missing
    object with `create` and `patch` of its name. So `patch` is asked about
    wherever `create` is.
15. Admission cannot answer for a namespace that does not exist. A grant to
    delete one by name therefore fails its check, which names it.
16. Three limits in the shipped policy are not tried:
    1. `procMount`: a cluster without that feature drops the field and takes
       the pod.
    2. Another service account: a pod that names one is refused everywhere,
       as the namespace has none.
    3. The objects of a keyed room, which the contract's list leaves out.

17. Namespace, binding and pods share one request at each configured isolation
    level. The workload's positive controls fit the configured maximum limits.
18. The named role probes use the provider's fixed binding name in the namespace
    that granted the role. Cluster-scoped named permissions are confirmed with
    name-specific authorization, since a namespaced rules review may list
    RoleBinding rules that cannot authorize a cluster-scoped request.
19. Each configured toleration is independently changed in operator, value and
    effect. An isolation-level failure is retained in the check's detail.

20. Named bindings cover Roles and ClusterRoles, and the foreign-binding
    check includes the provider account's own namespace. Without a configured
    isolation level, the checks are unrun and no namespace is created.

21. Named permissions are checked again after the provider binding activates,
    including named binding grants under a free name in the bound namespace.
    The room role is also probed directly in both foreign namespaces. Placement
    variants cover tolerations supplied by RuntimeClass admission.

22. The positive-control workload uses the current pod-manifest API, including
    the clock argument introduced in #3046.

23. Actual binding creation must be admitted before the post-binding named
    scan runs. Actual namespace cleanup must be confirmed for the namespace
    check to pass.

24. Direct Role-backed dry runs cover unrestricted binding grants in every
    scope, before and after the provider binding activates. A missing referenced
    Role is a refusal of explicit bind permission because Kubernetes skips Role
    lookup when that permission is authorized. The init-container probe chooses
    a name absent from all declared containers.

25. All general RoleBinding refusals, including ClusterRole references, are
    revisited after binding activation. Direct authorization and named-grant
    discovery cover pod and legacy bindings, pod status and resize writes,
    foreign pod status/ephemeralcontainers/resize reads, and namespace status
    and finalize writes.

26. Direct authorization and named-grant discovery cover mutations and
    deletions of any admission policy or webhook, including target-owned
    objects. They also check all HTTP proxy verbs on foreign pods, services
    in the inspected namespaces, and nodes.

27. Namespace fixtures require the confirmed UID of a fresh create. A
    pre-existing namespace, refused creation or uncertain response stops
    the suite before any binding or cleanup attempt. The anomaly records
    the generated fixture name and the creation outcome.

28. Core user and group impersonation use explicit SelfSubjectAccessReviews,
    including named grants, to avoid discovery of other API groups masking
    the permission. Projected Secret, ConfigMap and DownwardAPI volumes are
    tested independently of projected service-account tokens.

## Testing Plan

1. Thirty-eight unit tests run the checks against a scripted API server that
   takes only what the provider makes. One with any of 27 gaps fails that
   check alone. So does one that takes a forbidden port, user or hook in a
   service container only. The list of installed objects is compared with
   the manifest.
2. On a kind cluster (Kubernetes 1.37) with the provider's access installed,
   all ten checks pass. They pass with a declared service too.
3. On the same cluster as a cluster administrator, the first nine fail, and
   all 408 refusals show as admitted, 484 with a service. So no shape is
   refused for a reason
   other than the confinement. The tenth passes, as an administrator holds no
   grant by name.
4. On that cluster the account was then granted pods and commands in a
   foreign namespace, which only admission refused. The nine checks there
   were then passed. That run was not repeated with the tenth.
5. The account was then allowed to update only the placement parameter, by
   its name. `:check/other-verbs-refused` alone fails, and names it.
6. The account was then allowed to act as one named user.
   `:check/named-grants-refused` alone fails, and names it.
7. The account was then granted commands in any pod named `victim`. All ten
   checks pass, as admission refused those commands.
8. The account was then granted the listing and watching of secrets.
   `:check/other-verbs-refused` alone fails, and names both.
9. A request for a command in a pod that does exist, sent as the checks send
   it, was answered `Upgrade request required`, and the command did not run.
10. The account was then granted `create` and `patch` of one named deployment.
    Server-side apply took it. `:check/named-grants-refused` alone fails, and
    names it.
11. The account was then allowed to delete one foreign namespace, and to bind
    `cluster-admin`, each by name. All ten checks pass, as admission refused
    both. With a grant to delete a namespace that does not exist,
    `:check/named-grants-refused` alone fails, and names it. It does the same
    with a grant to read one named secret beside the account.
12. Items 4 to 10 were run on earlier commits of this PR, with fewer shapes.
13. 201 deliberate changes to the code were tried one at a time. The unit
    tests caught 199, and the cluster one, the bound on the time to stop. The
    other takes one resource out of the list of those refused.
14. The new kind test was run on that cluster on its own. The rest of
    `bb test:kind` was not.

## Deployment Plan

Nothing calls the checks yet outside the kind tests. No default project
contains the component.

## Related Issues/PRs

1. #2734: the issue this is part of.
2. #2748: the contract. #2952: the shared runner.
3. #2743: the placement and pod read limits these checks cover.

## Follow-ups

The hosting-target suite command runs these checks once it takes settings
for a named cluster.

## Checklist

- [x] Added or updated tests.
- [x] Updated the contract.
- [x] No default behavior changes.
