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
3. adds `install-access!`, which refuses an API server older than 1.30 and runtime settings whose
   node selector conflicts with a RuntimeClass's own, installs the policies and the parameter,
   checks that the API server enforces the policies and reads the parameter just applied, binds pod
   access in namespaces made under the earlier grant, and only then applies the grant.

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
   7. The pod policy's binding matches only namespaces labelled as the provider's
      (`matchResources.namespaceSelector`). The API server reads a binding's parameter before the
      policy's match conditions, so without the selector a missing parameter refused every pod in
      the cluster, by any account.
   8. The policy step now also installs `provider-probe`, a service account with no token, and the
      `miniforge-agent-environment-provider-probe` ClusterRole bound to it: `create` on namespaces
      and rolebindings, nothing else. It needs no `bind`: the installer binds the pod access role
      to it in the check's namespace, and RBAC lets an account bind a role whose rules it holds
      there. Each policy's match condition names it beside the provider. The pod access role
      moves from the grant step to the policy step, so the enforcement check can bind it before
      the grant.
   9. The pod policy's first validation refuses any pod labelled `miniforge.ai/parameter-probe`,
      which no provider pod carries. Its `messageExpression` appends the parameter's `digest`, so
      the refusal shows which parameter the API server reads. Without a `digest` key the
      expression fails and the plain message, naming no digest, is used.
2. `manifests.clj`: `pod-access-manifest`, the RoleBinding, built by `pod-access-binding`, which the
   backfill also uses.
3. `provider.clj`: provision creates the RoleBinding after the namespace and before the pod; a
   refused or lost binding create stops before the pod.
4. `access.clj` (new): derives the parameter from the settings and each RuntimeClass's own
   scheduling, with a `digest` key holding the content hash (the `content-hash` component) of its
   other entries. content-hash prints under pinned printer vars (#2760, merged from main), so a
   caller's `*print-length*` or `*print-level*` cannot make two placements share a digest; a test
   binds both to 0 and checks the digests are unchanged and still distinct, and fails with the pin
   removed. It runs the install, stopping at the first failure:
   1. read `kubectl version -o json` and refuse a server older than 1.30 (`server-unsupported`);
   2. read the classes, and refuse a settings node selector key that a class gives another value
      (`placement-conflict`, at the new `:step/placement-checked`), before anything is applied;
      then apply the policy step and the parameter;
   3. look up all three policies, their bindings and the parameter;
   4. run the enforcement check (`enforcement.clj`) with the digest just applied;
   5. backfill: apply the pod access RoleBinding in each namespace labelled as the provider's, except
      one being deleted and the check's own;
   6. apply the grant step.
5. `cluster.clj`: `runtime-class-scheduling` reads a class's node selector and tolerations. An
   admission policy's refusal now counts as a refusal. Its reason is Invalid by default, which
   kubectl prints as `The <kind> "<name>" is invalid: ...` with no `(Invalid)` token, so a refused
   create was reported as uncertain. This applied to pod refusals before this PR too.
6. `interface.clj`: `install-access!`, pinned to the API server the context names, like the provider.
   An optional third argument, `pause`, is called with the milliseconds between the check's rounds;
   it defaults to `Thread/sleep`. An interrupt ends the install with its failure as data, the
   interrupt still set.
7. `enforcement.clj` (new): the enforcement check. The installer makes a namespace labelled as the
   provider's and `miniforge.ai/install-probe=true`, binds the pod access role there to
   `provider-probe`, and impersonates that account (`--as`) for three server-side dry runs: an
   unlabelled namespace, a binding of the pod access role to another account, a pod within the
   restricted standard that names no isolation level, and that pod labelled as the parameter probe.
   A round passes when each is refused by the policy that must refuse it, with that policy's
   message, and the parameter probe's refusal names the digest just applied; an RBAC refusal does
   not count. Three
   passing rounds in a row, a second apart, let the install go on. After 30 rounds without that,
   the install fails with `policy-unenforced` before the backfill and the grant. When the last
   request not refused shows a stale parameter (another digest, none, or no parameter found), its
   message says so and says to restart the API server. An interrupt ends the rounds without a
   retry: one set again by a call it stopped, or one that ended a pause, gives `check-interrupted`,
   naming the round, with the interrupt still set. The check's namespace is deleted without waiting
   in a `finally`, whatever ended the rounds. The boundary stops a call made with the interrupt set
   at once, so the delete clears the interrupt for its own call and sets it again after.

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
   and pod toleration appear once. A node selector key the class gives another value is refused at
   install (`placement-conflict`). The plugin refuses such a pod (`setScheduling` in
   `plugin/pkg/admission/runtimeclass/admission.go` returns Forbidden on a conflicting key, from
   release-1.30 to master), so no pod at that level could run. Merging the class's value over the
   settings', as the parameter did before, let a pod naming the class's value, outside the nodes the
   settings name, pass both the plugin and the pod policy.
4. The node default is explicit: `<level>.runtime-class` is present and empty, and the pod must
   then name no class. A level missing from the parameter refuses the pod.
5. Departure from the review's runtime-class rule: a missing `runtimeClassName` is refused unless
   the parameter names the node default for that level. The shipped defaults run shared-kernel on
   the node default, so refusing every pod without a class would refuse them.
6. Departure on tolerations: the `not-ready` and `unreachable` NoExecute `Exists` tolerations stay
   allowed with a bound in seconds. DefaultTolerationSeconds adds them to every pod, and those
   nodes also carry a NoSchedule taint, so they cannot place a pod.
7. Minimum version 1.30, unchanged, and now checked by the installer. The RoleBinding policy reads
   `object.subjects[0].namespace` by that name. The admission plugin declares `object` as
   `cel.DynType` (`staging/src/k8s.io/apiserver/pkg/admission/plugin/cel/compile.go`, release-1.30
   and later), so a field is a map-key lookup by its own name; write-time validation of the policy
   uses the same environment (`pkg/apis/admissionregistration/validation/validation.go`). The
   escape to `__namespace__` applies only to typed variables (`cel/types.go`), enabled from
   compatibility version 1.31 (`cel/environment/environment.go`); here only `request` and
   `namespaceObject` are typed. On kind 1.37, `.namespace` works and `__namespace__` reads as
   absent. On kind 1.30.13 the binding policy refused its 7 rows and admitted the provider's own
   binding (Testing Plan 2.9), so `.namespace` works there too. 1.30 is also the first release
   serving ValidatingAdmissionPolicy v1.
8. A RuntimeClass whose own tolerations are not exact (an `Exists`, another effect, seconds) makes
   every pod at that level refused, by the exact-toleration rule. Install succeeds; the refusal
   names the rule.
9. The probe account and its rights stay after the install. It has no token: acting as it takes the
   right to impersonate it or to request its token. Its cluster-wide rights are a subset of the
   provider's grant, and every policy confines it as it confines the provider, so it can do nothing
   the provider cannot. Each install applies it again. Removing it after the grant would add a step
   that can fail once the grant is in place, without narrowing what any account can do.
10. The backfill grants nothing the provider could not do itself: the binding policy already lets
    it bind the pod access role, to itself, in any namespace labelled as its own.
11. The parameter probe works on 1.30, read in the source and run on kind v1.30.13 (Testing Plan
    2.9). There the validating policy plugin compiles each
    `messageExpression` with `params` declared when the policy has a `paramKind`
    (`admission/plugin/policy/validating/plugin.go`), and write-time validation allows `params` in
    it on the same condition (`pkg/apis/admissionregistration/validation/validation.go`). A
    message expression that fails at run time falls back to `message` (`validator.go`; the v1 API
    documents the same). A refusal reports the policy's first failed validation
    (`dispatcher.go`), so the probe's validation comes first. The digest changes only when the
    entries do; a stale parameter with the same entries as the one applied passes, as it places
    pods the same way.

## Testing Plan

1. Unit tests (`agent-environment-kubernetes`, JVM): 80 tests, 462 assertions, 0 failures at the head. Each commit
   was also tested on its own tree: 65 tests after the first, 67 after the second; in the review round 70, 71,
   71, 73 and 75 tests after `7b55e5014`, `8ecf11335`, `06cd87535`, `8059944f7` and `4ed541f93`; in the second
   review round 76 and 77 after `81c271f23` and `ba145b983`; in the third, 78 and 80 after `f4877733e` and
   `dcef2d0c5`.
2. Kind: a local kind cluster, Kubernetes v1.37.0, one node, podman, kubectl client v1.34.1.
   `bb test:kind` at `63fea1f77`: 22 tests, 143 assertions, 0 failures. Of these, the new
   `provider-confinement-test` namespace is 5 tests and 47 assertions. An earlier run, right after the
   upgrade check below, failed 12 assertions, every one from the pod policy reading an old parameter
   (Known Limits 4); after the API server restarted, none failed.
   The namespace creates its pods and bindings as the provider account (`--as` its service account) in a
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
   5. Parameter deleted: the provider's own pod refused (`no params found`), and an administrator's pod in
      `default` admitted, since the pod policy's binding matches only the provider's namespaces. Installed
      again: admitted.
   6. The existing `kind-conformance-test` namespace, with the new `:step/pod-access` provision step.
   7. Upgrade and order check, a scratch script on the same cluster, not part of the suite; 17 checks, all
      passed. Under `main`'s policy and grant steps, an environment provisioned as the earlier provider did
      (no RoleBinding; the provider read pods cluster-wide). Then `install-access!` from this PR: every step
      applied, the backfill bound the pod access role in that namespace, cluster-wide pod access was gone,
      and as the provider `observe` reported the environment ready and exec exited 0. Then, with the grant's
      ClusterRoleBinding deleted (the provider could not create namespaces), `install-access!` again,
      recorded: nine dry runs as `provider-probe`, refused in turn by the namespace, RoleBinding and pod
      policies, all before the grant was applied; afterwards the provider could create namespaces.
   8. Stale parameter check, a scratch script on the same cluster, not part of the suite; 9 checks, all
      passed. This PR's install; `main`'s policy step applied over it; then this PR's install with one more
      toleration on the shared kernel. That install stopped at `:step/policy-enforced`, with no backfill or
      grant: the parameter probe's refusal named the earlier digest, not the one applied, and the message
      said to restart the API server. After restarting only the kube-apiserver container, the same install
      applied every step. The full suite then passed again (22 tests, 143 assertions).
   9. Kubernetes v1.30.13, the oldest minor the install accepts. A temporary kind cluster, created with
      kind v0.33.0 and podman and deleted afterwards, on
      `kindest/node:v1.30.13@sha256:397209b3d947d154f6641f2d0ce8d473732bd91c87d9575ade99049aa33cd648`,
      the newest 1.30 image kind publishes (kind v0.29.0's release notes). `bb test:kind` at `63fea1f77`
      with the same kubectl client: 22 tests, 143 assertions, 0 failures, both namespaces run, so rows 1
      to 6 hold there. The stale parameter reproduction of 2.8 then ran there, 9 checks, all passed: with
      `main`'s policy step applied over this PR's, the install with one more toleration stopped at
      `:step/policy-enforced`, its refusal naming the earlier digest and its message the restart; after
      only the kube-apiserver container restarted, the same install applied every step; both mutants
      stopped at the check.
3. Mutants of `provider-rbac.yaml`. Each was installed with `install-access!` on kind and the confinement
   namespace run against it. All 25 of the first round were killed, and the unmutated file passed after each
   run. In the review round a scratch script served 5 more through `install-access!`, from scratch copies,
   and checked the install's steps or ran the named test: the 4 rows after `Parameter required`, all
   killed. The fifth, the probe's ClusterRole without `bind`, survived: the check still passed, because the
   probe holds the pod access role's rules in the check's namespace. The right was unused, and `7a23d592c`
   removes it. The row column names the row built to hit that check.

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
   | Probe matched like the provider | install stops at the check | probe dropped from the namespace policy's match condition |
   | Probe matched like the provider | install stops at the check | probe dropped from the binding policy's match condition |
   | Probe matched like the provider | install stops at the check | probe dropped from the pod policy's match condition |
   | Pod policy only in managed namespaces | parameter deleted: an admin pod in `default` | binding's `namespaceSelector` removed |
   | Parameter read is the one applied | install stops at the check | message expression without the digest |

   The last row ran in the stale parameter check (2.8), with a Clojure mutant beside it, the parameter
   applied without its digest; both stopped the install at the check.

4. Mutants of the Clojure changes, against the unit tests: 15, all killed. Provider: pod created though the
   binding failed; no binding made. Manifests: subject in the environment's namespace; the cluster-wide role
   bound. Access: class selector not merged; class tolerations dropped; duplicates kept; node default left
   missing; install going on past a failure; lookup skipped; class read failure ignored. Cluster: a policy
   refusal not counted as a refusal; an unreadable class read as absent; selector keys keywordized. Interface:
   settings not checked before install. In the review round, 21 more, loaded into the JVM only, all killed
   (three survived the first run and got tests in `8869f6728`). Version gate: skipped; compared the wrong way.
   Backfill: terminating namespaces kept; a failed apply or list ignored; the check's namespace not left out;
   run after the grant; bound to another subject. Install: check skipped; its failure ignored. Check: any
   failure counted; another policy's refusal counted; the count not reset; one round enough; no
   pause; a round ignoring its results; dry runs not impersonating the probe; its namespace not deleted, or
   not labelled; no probe binding; a refused probe binding ignored. In the second review round, 9 more, all
   killed: the digest dropped from the check's expected message; the digest left out of the parameter, or
   taken over nothing; the check given no digest; the parameter probe not labelled, or not asked for; the
   stale parameter message never chosen; any pod policy refusal read as stale; no parameter not read as
   stale. In the third review round, 9 more, all killed. Placement: the conflict step removed; no conflict
   ever found; a key the settings leave out read as a conflict. Check: the namespace delete not in a
   `finally`; the interrupt not cleared before the delete, or not set again after it; an interrupted
   pause retried as a round; an interrupt from a call not checked; the pause's interrupt not set again.
5. Covered by unit tests only: provision stopping before the pod when the binding is refused or its answer lost;
   the install stopping at a failed class read or lookup, and refusing invalid settings; a RuntimeClass's
   selector keys read unchanged and an unreadable class reported as an anomaly; kubectl's `is invalid` text
   counted as a refusal (the fixture is the text kind printed); a server older than 1.30 refused before any
   other call, an unreadable version, and a managed cluster's `30+` minor; a refused backfill binding or an
   unreadable namespace list stopping the install; the check timing out after 30 rounds, an RBAC refusal not
   counted, and a refused probe binding; the parameter probe's refusal naming no digest, or the pod policy
   finding no parameter, read as stale; a class selector conflicting with the settings stopping the
   install before anything is applied; a dry run or a pause interrupted, stopping the check with its
   namespace deleted and the interrupt set; a throw from the rounds still deleting the namespace.
6. Not run on K3s or EKS. Not observed: RBAC cache lag between the binding and the pod on a multi-server
   cluster. Run on kind: v1.30.13 and v1.37.0, the two ends. Versions 1.31 to 1.36 were read in the API
   server source (Design Notes 7 and 11), not run.

## Standards Notes

1. New Clojure files carry the Apache header and stratum metadata; no namespace exceeds three
   layers. Failures are data: `install!` returns its steps and the failed call's result, and a
   failed RuntimeClass read is an anomaly.
2. One new catch: `paused!` catches the `InterruptedException` a pause throws, with `try+`, sets
   the interrupt again and answers false, so the rounds end with data rather than a throw.
3. Departure: the kind test sleeps a second between polls while a new policy or parameter loads,
   as the existing kind suite does for readiness. The testing standard forbids sleeps; the API
   server gives no event to wait on here.

## Known Limits

1. The enforcement check cannot show that every API server enforces the policies. kubectl cannot pick one
   API server among several behind one address, so each dry run may reach any of them. Three passing rounds
   in a row, a second apart, bound the time a server may still lack a policy; a server that never loads one
   is caught only if a round reaches it.
2. RBAC cache lag: a server that has not yet seen a new RoleBinding answers Forbidden. The check retries
   that as a round not passed; for the provider's own binding, a pod create right after it on a
   multi-server cluster could still be refused, which fails the acquire.
3. A namespace that starts terminating, or is deleted, between the backfill's list and its apply fails the
   install before the grant; installing again succeeds.
4. Stale placement parameter, now caught by the check. On Kubernetes 1.30 through at least 1.37.0, when no
   policy uses a ConfigMap parameter for a moment and then one does again, the API server keeps a stopped
   ConfigMap informer, and the pod policy reads the parameter as it was until the API server restarts.
   Upstream fixed this in kubernetes commit 8c5cce6052 ("Keep core-type paramKind informers running when a
   policy is unbound"), which v1.37.0 does not contain. A rollback to `main` followed by another upgrade
   does this. The parameter probe's refusal then names the old digest, or no parameter is found, so the
   install stops before the backfill and the grant with `policy-unenforced`, whose message says to
   restart the API server. On kind v1.37.0 and v1.30.13 this was reproduced and caught (Testing Plan 2.8
   and 2.9). A fresh install or
   an upgrade from `main` does not unbind the parameter kind.
5. Not run on K3s or EKS. Run on kind at v1.30.13 and v1.37.0. Versions 1.31 to 1.36, between those
   ends, were read in the API server source, not run.
6. A create of the check's namespace that times out or is interrupted can still reach the API server.
   The install then fails at `:step/policy-enforced` before any round, and that namespace, empty
   and labelled `miniforge.ai/install-probe=true`, stays until deleted by hand.

## Deployment Plan

1. Install with `install-access!` instead of the two `kubectl apply` steps, with the settings the
   provider runs under, as an account that may create cluster roles and admission policies. There
   is no command for it yet; call it from a REPL on the component. Install again after changing the
   runtime settings or a RuntimeClass's scheduling.
2. Upgrade order. The install binds pod access in every namespace already labelled as the provider's
   before it replaces the cluster-wide role's rules, so environments made under the earlier install
   stay readable. A provider without this PR makes no binding, so it cannot read pods in a namespace
   it creates after the install. A provider with this PR against the earlier install cannot create
   its RoleBinding, and provision fails before the pod. Deploy both together.
3. The installer impersonates `provider-probe`, so it needs `impersonate` on that service account in
   addition to creating cluster roles and admission policies.
4. A cluster with more than one API server is not cleared for native use by the install alone: the
   check's dry runs reach whichever servers the context's address sends them to (Known Limits 1).
   Before native use there, run `bb test:native` with the provider's token, as #2672's plan already
   requires, and run the provider-confinement tests against that cluster. Those tests run today only
   against a loopback kind cluster (`cluster-target/kind-target`), because they install as an
   administrator and delete the parameter, so a multi-server cluster stays uncleared until they have
   a native target, which this PR does not add.

## Related Issues/PRs

1. Closes #2743.
2. PR #2672 (merged): the native harness and the two-step install this replaces.

## Checklist

- [x] Unit tests for the manifests, the binding order and the parameter derivation
- [x] Kind rows run as the provider account
- [ ] Copilot review addressed
