<!--
  Title: Miniforge.ai
  Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
  Licensed under the Apache License, Version 2.0. See LICENSE in the repo root.
-->

# PR: check that a cluster keeps others out of what is the provider's

## Overview

This PR adds a tenth check to `run-refusal-checks`: `:check/other-principals-refused`.
It asks a cluster, as each principal the owner names, for what only the provider or the
owner's administrators may do. Each request must be refused. API surface class 1:
in-process functions and EDN values.

## Motivation

The [contract](../architecture/hosting-target-contract.md) says in its cluster section,
item 6, what a cluster must refuse tenants. Nothing checked it. Part of #2734.

## Layer

Application: a check over the Kubernetes provider, in its own component. Only the opt-in
`agent-environments` project uses it.

## Changes in Detail

1. `other_principals.clj` holds what is asked as each principal:
   1. Creating a pod, or any built-in controller that makes pods, in an environment's
      namespace, and in the namespace of the provider's account under that account and
      under the namespace's default account. Each kind is tried again in both without the
      provider's labels, under both accounts, as admission may guard only the pods that
      carry them. A pod is also tried with neither those labels nor its owner, the
      environment's namespace, and under another name, as admission may reserve the
      provider's.
   2. Creating a role binding in an environment's namespace. In both namespaces and
      across the cluster, binding the principal itself to the provider's role and to each
      role its grants let it bind. In both namespaces, binding itself to a Role no one
      makes, which Kubernetes allows only to one that may bind every Role. Making itself
      the subject of a binding that exists: the provider's own, `cluster-admin`'s and the
      provider's across the cluster whatever its grants say, and each one its grants name,
      by a forced apply that reads nothing first. Where it may patch or update bindings of
      any name and bind some role, a binding to that role may exist that none of these is,
      so the check fails. Across the cluster, binding is asked of the cluster itself: a
      grant to bind in a namespace makes no ClusterRoleBinding. Each is tried with the
      principal named as a User, as its ServiceAccount when it is one, and as each group
      the cluster says holds it, as admission may judge each apart. A principal the
      cluster names no groups for fails the check, as one it cannot name does, and so does
      a probe whose own lookup of the name or groups fails.
   3. Making or changing a Role in both namespaces, or a ClusterRole, with rules the
      principal lacks, of any name and of each name its grants give. Kubernetes allows that
      only to one that may escalate the role too. A role bound to the principal then gives
      it whatever it writes there, and a ClusterRole made with an aggregation label adds
      its rules to roles such as `edit`. A make carries no name to Kubernetes, so only
      escalating a role of any name counts for it. A role made by name is made by a patch
      or an update, which are asked of that name.
   4. Running a command there, and in the account's namespace. Adding a container to a pod
      in both, as `kubectl debug` does. Creating a network policy, a quota and a default
      limit in both, and a volume of a node's disk. Each thing that
      `protected.clj` lists, of any name and of each name its grants give.
      Reaching a node's kubelet through its proxy, of any node and of each node its grants
      name: the kubelet runs a command in any pod on its node for that alone, and asks
      nothing of `pods/exec`.
   5. Impersonating users and groups, and accounts in both namespaces, of any name and of
      each name its grants give, and making the token of any account there. Taking the
      token of each account `install-access!` makes, or impersonating it. Constrained
      impersonation asks two things, both asked here. The first is that the principal may
      act as an account, any user, or a node, asked in the authentication API group. The
      second is that it may do something so, a grant of `impersonate-on:<mode>:<verb>` or
      of every verb. It is asked whether or not the cluster turns it on. Creating a
      Secret that Kubernetes fills with the provider account's token, or one of no type,
      which admission may let through where it refuses the first. Reading Secrets in the
      account's namespace, patching them, which the server answers with the whole Secret,
      and deleting all of them, which answers with each one deleted. Each is asked, not
      tried. Getting a client certificate from the cluster's
      `kube-apiserver-client` signer, which signs one for any user name, each account's
      included. Or from `kube-apiserver-client-kubelet`, which signs one for any node's
      name, and a node may make the token of each account its pods run as. One route is
      making a request, approving it, by any name or one a grant gives, and approving for
      either signer or their domain. Approving for a signer is asked by an access review
      of the certificates API's signers: kubectl would ask the core group, as no API
      serves signers. No read is asked there: the server answers an
      approval with the whole request, the certificate included once signed. The other is
      making a request as a node client, which the cluster's own approver approves, and
      reading it back, by a read, a write to it or its status, a read of its approval, or
      a delete of all requests, each of which the server answers with the whole request. A
      delete of one answers with a status alone. A request may also be made by a name a
      grant gives, as a server apply makes it: Kubernetes asks to create it under that name,
      and to patch it. Its approval must then reach that request, by any name or its own.
      The patch that makes it answers with it, so it reads it back too. The certificate
      counts as admitted where every step of a route is. No request is made.
   6. Changing or deleting each object `install-access!` makes, the environment's
      namespace, and the role binding in it. A change to a role empties its rules: a change
      that keeps them is refused to a principal without them, and one that empties them is
      not. It is a forced apply, which reads nothing first, so a principal that may patch
      roles but not read them is still found. Writing each Namespace's status, or
      finalizing it, is asked about too, as Kubernetes keeps a change to its labels made
      through either. A delete of every Namespace is not asked about, as Kubernetes
      offers none. A finalizer alone, and an owner alone, is added to each object too, as
      Kubernetes skips its bind and escalation checks for such a change. A finalizer
      keeps the object, and its namespace, from deletion. An owner that does not exist has
      the object deleted. A delete of all is sent for each object's kind, selecting the
      object by name. It names no object, so admission is asked of each with no name.
   7. What the principal's own grants name single objects for, in both namespaces. Each
      named workload is applied on the server, and a command and an added container are
      tried in each named pod. A named Secret is not applied, since the answer to a patch
      holds the Secret. It is asked about with the Secret reads.
2. `protected.clj`: a table of verbs and resources that are asked about by permission.
   1. In both namespaces: patching, updating and deleting a workload, a network policy, a
      quota or a limit, or all of them. Changing a pod's resources, a controller's scale,
      and the status of a pod, a controller or a quota. Making an autoscaler for a
      controller, and making, changing or deleting a ControllerRevision. Evicting a
      pod, and binding one to a node. Attaching, forwarding a port, and sending a request
      through the proxy.
   2. Of the cluster: making, changing or deleting an admission policy, a webhook, a
      node, a RuntimeClass or an API service. Making or changing a PriorityClass. Changing
      a volume, as a server apply makes one with a patch of its name.
3. `subjects.clj`: the ways a binding may name a principal: as a User, as its
   ServiceAccount when it is one, and as each group that holds it.
4. `refusal_target.clj`: a dry run of a server apply, of a patch, and of a delete of any
   object, or of all of a kind with one name. A forced apply takes the fields it sets from
   their owners. An access review asks about impersonation and signers in their own
   groups, and about an account's constrained impersonation in its namespace. A binding
   to a Role that does not exist counts as refused whichever resource the answer names:
   the API server names the binding's from Kubernetes 1.32, and the Role's before. #2991's
   check knew only the second, so it failed on a current cluster.
5. `run-refusal-checks` takes `:other-principals`: a runner for each name. At each
   level it runs after #2991's checks, so its wrong answers come last.
6. The contract's item 6 names changing and ending workloads, reaching into them, the
   account itself and what confines its pods. It warns of Kubernetes' own `edit` role.
7. The cluster qualification command expects the new check, and passes on the principals
   that the target file names in `:cluster/other-principals`.

### Decisions

1. **The owner names the principals.** No account can list whom an owner trusts. Without
   one the check is unrun.
2. **A principal must be someone.** A caller without credentials is refused everything,
   so it shows nothing. It fails the check, and so does the provider's own account. So
   does each principal where the provider itself cannot be named.
3. **Changes are dry runs.** Patching and deleting go through permission and admission,
   and store nothing. kubectl sends no updates, so permission is asked for those. Where it
   is given, admission's answer to the patch decides. A delete of all is sent itself, in
   a dry run, as admission sees no name in it and may let it through where it refuses a
   delete by name.
4. **Grants of single objects are read from the API server's list.** Asked about a kind
   as a whole, RBAC refuses what they give. When a principal's grants cannot all be
   listed, the check is unrun, unless an answer was already wrong. A create and a delete
   of all carry no name, so a grant of one object gives neither, though `kubectl auth
   can-i` says that it does. `grants.clj` holds that rule, and neither is asked by name.
5. **The token is asked about, never asked for.** A successful request would hand out the
   provider's token. An owner who refuses it in admission alone sees this check fail.
   The token Secret is created in a dry run only, so Kubernetes never fills it. A
   change of a role to rules its changer lacks is asked about too: which roles are bound
   to the principal cannot be read as it.
6. **A question about an object of no namespace is asked of the cluster.** `kubectl auth
   can-i` otherwise asks in the kubeconfig's namespace, where a RoleBinding's grant would
   answer for a change across the cluster that it does not allow. A Namespace is the
   exception: Kubernetes makes a request about one in that namespace, so it is asked
   there, where a RoleBinding may grant a change to it.
7. **The table came from the API itself.** Reviews had found one missing permission at a
   time. So the 118 resources and subresources that a Kubernetes 1.37 cluster can write
   or connect to were compared with what the check asked. A second pass compared each of
   their verbs, after a review found that making a node was not asked about. The status
   of every controller and ControllerRevisions were left out as harmless until a review
   named a Job's status. Tried on a cluster, they were not. Left out, as item 6 does not
   name them:
   1. Reading logs, reading objects other than Secrets, and Secrets in an environment's
      namespace, where the provider makes none.
   2. Services, endpoints and ingresses. They send traffic to a pod, which its network
      policy still judges.
   3. The status of any other object. An autoscaler's controller, for one, reads it only
      to label a metric.
   4. What the provider's pods do not use or depend on, such as claims, storage and device
      classes, events, disruption budgets, custom resource definitions, flow control and
      pod certificate requests, for which Kubernetes ships no signer.
   5. Kinds that an extension adds, as a network plugin's own policies. The cluster's
      list of built-in kinds does not hold them.

   An owner who refuses one of the table's writes in admission alone sees this check fail,
   as with the token.

## Testing Plan

1. The unit tests run the check against scripted API servers. A principal that may do
   everything is admitted to each thing asked for, and stores nothing.
   1. Grants that name the provider's pod, a Deployment, a Secret and a role to bind are
      tried by those names.
   2. Grants that cannot all be listed leave the check unrun, unless a pod was admitted.
   3. The table of what a principal may do asks as all its principals in one run, at one
      isolation level, so it stays a fast component test (rule 310). Each principal's
      wrong answers must still be its own.
2. On a kind cluster (Kubernetes 1.37), with this branch's code:
   1. The provider confinement tests pass, the refusal checks among them. An account
      granted nothing passes. The cluster administrator is admitted to everything a probe
      asks for, so no request is refused for its form. It gets six unknown answers, for
      bindings no probe names.
   2. An account with the built-in `edit` role, granted cluster-wide, fails with 208
      wrong answers at one isolation level, each admitted. It may take the provider
      account's token and run commands in its pods.
   3. Two accounts pass: one that may create and escalate one named role, and one that
      may create any role and escalate one. Sent by hand, a create, an apply and an
      update were refused to both. One that may also patch the named role fails, for
      that patch alone.
   4. By hand, in dry runs, an account granted only `pods/eviction` was let evict a pod
      and refused a delete of it. So was one granted that by the pod's name.
   5. By hand, accounts granted one more write each. Dry runs let them bind a pending pod,
      by either request, and change a pod's labels through its status. They also let them
      register a webhook, add a network policy, taint a node, raise a quota through its
      status, and send a built-in API group to another server. A default PriorityClass one
      of them made for real gave its priority to a pod that another account tried. One
      granted a single volume by name made it by a server apply, in a dry run. One that
      could only create nodes registered a made-up one for real, and a pending pod was
      placed on it within 2 s. One that could only patch `jobs/status` ended a running
      Job, one that could only patch `cronjobs/status` started one, and one that could
      only make and delete ControllerRevisions changed what a StatefulSet's next pod ran.
   6. An account that may get one Secret and delete all of it by name fails for the get
      alone. Kubernetes refused it the delete, narrowed to that name too.
3. 117 deliberate changes to the code, one at a time, were each caught by the unit tests.
   So were dropping the token Secret, the Secret of no type, and the Secret reads and
   added containers, applying a named Secret, ignoring escalation, dropping the role
   rewrites, role makes, or the names a grant gives them, counting the escalation of one
   name for a make of any, asking by name about a create or a delete of all, dropping the
   ordinary pod or leaving it its owner or name, a workload's delete, the delete of all or
   the eviction, or the names a grant gives an eviction, dropping the workloads without
   labels under either account, asking about objects of no namespace in one, taking a
   namespace's bind grants for the cluster's, asking about a Namespace across the cluster,
   dropping its status or finalize, asking about a delete of every Namespace, dropping the
   probe account's token, the token of any account, or the node proxy, and, for the
   certificate, taking one step for all three, dropping the approval names a grant gives,
   the signer's domain, the kubelet's signer, the route the cluster approves, its read,
   the writes or status calls that read, the approval's read, the delete of all, or the
   names a grant gives that read, or the whole certificate question. So were asking about
   signers as kubectl does, taking a named delete's answer for a delete of all, reading a
   delete of all that deleted nothing as admitted, and dropping the finalizer or the owner
   change. So were dropping the routes through a request made by name, taking its names as
   a create without a name does, letting another name's approval count, and dropping the
   route the cluster approves for it, and dropping the delete of all Secrets from the
   Secret reads. So were seven changes to constrained impersonation: counting it with no
   grant to act, dropping a grant of every verb, the account's namespace, the
   authentication group, the installed accounts by name, or the node mode for a pod's own
   node, and taking one mode's grant to act for another's. So was taking a provider that
   cannot be named for one that differs from the principal. So were knowing only one of
   the two answers for a Role that does not exist, and taking any object not found for
   one. So were 38 changes to `protected.clj`'s table and its use: dropping an entry, the
   names a grant gives, or a subresource, asking of the cluster in a namespace, and making
   the network policy, the quota or the volume a harmless one.
4. Every cluster test, `bb test:kind`'s set of 39, was run on two such clusters, with
   main and #3310 merged in. They ran under Babashka. All pass.
   1. `room-key-test` needs a Linux `kubectl`, and was given one.
   2. `worker-egress-test` does nothing on kind. It needs a native cluster.
   3. The rule for requests that carry no name came after that run, and so did the pods
      nothing owns, the deletes and `protected.clj`. The provider confinement tests, which
      run these checks, passed again with each.
   4. Without #3310, `room-key-test` and two tests of `http-checks-test` fail. The cause
      is an admission policy on main, which this PR does not touch.
5. Some of item 3's changes ran before this branch was rebuilt on main, with #2991's
   checks, and have not been run since.
6. Two project tests: the qualification gate names each check the real fixture returns,
   and a target file's principal is called as itself, at the provider's server.

## Size

MINIFORGE_PR_BUDGET_OVERRIDE: 1735 of 600 reportable lines. The lines past 600 are a fix
the cluster run asked for, in how a missing Role is read, and the last thirty-four review
fixes: emptied roles, bindings across the cluster, pods under the default account,
bindings that exist, ServiceAccount and Group subjects, patched Secrets, scaled
controllers, any Role, impersonation, bindings no probe names, Secrets of no type, role
rewrites and makes, workloads without the provider's labels, each account's token and node
proxies, certificates from the cluster's signer, signer reviews, deletes of all, changes
of a finalizer or an owner alone, requests made by name, deletes of all Secrets,
constrained impersonation, a provider that cannot be named, requests that carry no name,
pods that nothing owns, deleting, evicting, binding and resizing pods, admission webhooks,
pods under names of their own, making nodes, and controllers' status and revisions. Each
probes one more way past contract item 6. Split off, the check would ship passing
principals that it knows can get past it.

## Deployment Plan

This follows #2991, which has merged. Nothing calls the checks yet outside the kind
tests. No default project contains the component.

## Related Issues/PRs

1. #2734: the issue this is part of.
2. #2991: the nine checks this joins.
3. #3310: fixes the policy that the cluster run of this PR found at fault.

## Checklist

- [x] Added or updated tests.
- [x] Updated the contract.
- [x] No default behavior changes.
