<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent-environment-kubernetes): checks that a cluster confines the provider account

## Overview

This PR adds `run-refusal-checks`: nine checks that a Kubernetes cluster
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
2. `refusal_target.clj` asks the cluster. It makes one namespace the way the
   provider does, with the provider's role binding, and deletes it under its
   UID afterwards. The rest are server dry runs, `kubectl auth can-i`
   questions, and commands for a pod that does not exist. No pod runs.
3. `refusal_checks.clj` has the checks, which run through the `conformance`
   component:
   1. `:check/foreign-namespaces-refused`: a namespace not marked as the
      provider's, or with weaker pod security, and deleting another's.
   2. `:check/foreign-bindings-refused`: another role, another subject, or a
      namespace the provider did not make.
   3. `:check/foreign-pods-refused`: creating a pod, running a command in
      one, or reading one, in a namespace the provider did not make.
   4. `:check/host-access-refused`: host namespaces, ports and volumes,
      service account tokens, high priority, and a long time to stop.
   5. `:check/privileges-refused`: root, no seccomp, capabilities, privilege
      escalation, and init containers.
   6. `:check/probes-and-hooks-refused`: each probe and hook the kubelet
      would send from the node.
   7. `:check/runtime-class-refused`: an isolation level's pod on another
      RuntimeClass, or on none, with its scheduling kept.
   8. `:check/placement-refused`: a node, a scheduler, a node selector or a
      toleration other than the configured ones.
   9. `:check/other-verbs-refused`: secrets, roles, policies, and the rest of
      the API the provider does not use.
4. The pod checks run at each isolation level in the settings.
5. `run-refusal-checks` in the interface validates the settings and pins the
   API server, as `create-provider` does.
6. The kind tests run the nine checks on the confined fixture.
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
7. The bindings are tried before the provider's own is stored. Each then
   carries the provider's fixed name, as a cluster may allow no other.
8. A namespace the checks could not delete stays, named `mf-env-refusals-`
   and an id.

## Testing Plan

1. Eight unit tests run the checks against a scripted API server that takes
   only what the provider makes. One with any of eight gaps fails that check
   alone.
2. On a kind cluster (Kubernetes 1.37) with the provider's access installed,
   all nine checks pass.
3. On the same cluster as a cluster administrator, all nine fail, and all
   110 refusals show as admitted. So no shape is refused for a reason other
   than the confinement.
4. On that cluster the account was then granted pods and commands in a
   foreign namespace, which only admission refused. All nine pass.
5. 58 deliberate changes to the code, one at a time, were each caught: 57 by
   the unit tests, and the bound on the time to stop by the cluster.
6. The new kind test was run on that cluster on its own. The rest of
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
