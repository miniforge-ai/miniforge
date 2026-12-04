<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent-environment-kubernetes): Kubernetes provider for the environment contract

## Overview

Third of three PRs for issue #2507. It implements the agent-environment provider protocol on
Kubernetes over the settings, manifests, kubectl boundary, cluster reads and UID-bound delete from
the first two PRs, and runs the contract's conformance suite against a real local kind cluster
through a new `bb test:kind` task.

API surface class 1: in-process EDN.

## Layer

Adapters: the provider. Base branch: `feat/agent-environment-kubernetes-cluster-reads`, which is
PR #2583; this PR retargets to `main` once PRs #2588, #2582 and #2583 merge.

## Motivation

Issue #2507 asks for a native environment provider that acquires, inspects, executes in, copies
to and from, and releases a guarded tenant namespace under durable leases. The lease ledger and its
reconcile and cleanup paths are already on `main`; this is the provider they drive. It is rebuilt
from PR #2457 with these changes found while re-reviewing that code:

1. The UID guard on every call returns the read's anomaly when the namespace cannot be read, instead
   of `target-missing`, and refuses a target that names no UID even when the name is absent (both
   sides nil used to compare equal).
2. `observe` returns that anomaly instead of an absent namespace, so reconcile and cleanup never
   read an API outage as "nothing exists". The lifecycle already handles an anomaly from `observe`:
   reconcile leaves the entry as it is, cleanup records nothing as verified.
3. A pod create whose answer was lost is `:outcome/uncertain`, not `:outcome/failed`; only an API
   refusal is failed.
4. Release always deletes under the target UID through `release/delete-namespace!`, and a target
   with no UID deletes nothing by name.

## Changes in Detail

1. `provider`: `KubernetesProvider` implements `EnvironmentProvider`:
   1. `capabilities`: the isolation levels the settings map, and the ceilings.
   2. `probe`: API readiness, the RuntimeClass when the level names one, and nodes matching its
      selector. No fallback to the node default.
   3. `provision!`: the namespace, then the pod; a refused pod is a partial provision the lifecycle
      cleans up.
   4. `observe`: the namespace UID and labelled generation; ready only when the pod is Ready on the
      RuntimeClass its isolation label maps to.
   5. `exec!`, `write-file!`, `read-file`, `cancel!`: run in the workload container only while the
      namespace carries the target UID. Cancel signals everything but the keep-alive and is applied
      only when nothing else is left running.
   6. `deprovision!`: the UID-bound delete, with a runner deadline that covers its wait.
2. `cluster`: `exec`, `create!` and `runtime-class?`, the calls only the provider makes.
3. `interface`: `create-provider` (returns the `invalid-settings` anomaly for bad settings) and
   `kubectl-run`, the default runner, for callers that wrap it.
4. `bb test:kind`: runs `projects/agent-environments/kind`, a test root outside the one
   `bb test:integration` discovers, under a new `:kind` alias. `test_runner_test` pins that CI's
   integration run discovers none of those tests and that the new launcher sanitizes git's
   environment like the others.
5. `kind_conformance_test`, from PR #2465: refuses any context not named `kind-*` and any run
   without a dedicated kubeconfig file, so it never reaches a shared cluster; unconfigured, it fails.

## Testing Plan

1. Brick tests against a scripted kubectl: settings refused at creation, preflight reasons, offered
   isolation, provision step outcomes (applied, a refused pod as partial, refused or vanished
   namespace failed, lost answers uncertain), a lost pod create uncertain, failed file commands
   keeping path and output, cancel outcomes, `observe` reporting the generation and an unreadable
   namespace as an anomaly, calls refused on a recreated namespace, an unreadable namespace or a
   target with no UID (no exec sent), and release outcomes (no delete sent for a target with no UID).
2. Mutation checks, each failing the tests named: the guard without its UID check, `observe` taking an
   unreadable namespace as empty, a lost pod create as failed, and release without the UID check.
3. `bb test:kind` against a local kind cluster (Kubernetes v1.37.0, kubectl v1.35.0, podman provider):
   4 tests, 17 assertions, in about five minutes, rerun on the final code after each change below
   it in the stack (the bounded kubectl boundary, then the `--ignore-not-found` read):
   1. the full conformance suite, every check passed, the cleanup and partial-provisioning checks
      included;
   2. a dedicated-kernel request refused at preflight, and the API refusing a pod whose RuntimeClass
      is absent, so nothing runs on the node default;
   3. a namespace recreated under the same name, then released under the old UID: the release reports
      the old one gone and the newcomer still exists.

   No namespaces were left behind.
4. `test_runner_test` and `opt_in_profile_test` pass; `poly check`, clj-kondo and stratum-lint are
   clean; pre-commit passed on every commit.

Not verified: a real EKS cluster, Nitro Sandbox or any sandboxed RuntimeClass. Everything here is
scripted or local kind evidence and stays unqualified for the pilot.

## Deployment Plan

Nothing deploys. The component is opt-in; no default project depends on it. `bb test:kind` is a
manual task; no CI job runs a cluster.

## Related Issues/PRs

Issue #2507; parent tracker issue #2439. Depends on PRs #2588, #2582 and #2583. Supersedes PR #2457 and
PR #2465. Follow-ups under issue #2507: path and symlink scoping for file calls, readiness of
declared services with a bounded wait, cluster and profile binding, and the lease-holder principal
and grant rechecks before provider dispatch.

## Checklist

- [x] Provider implementing the environment protocol, with tests
- [x] Conformance suite passing on kind
- [x] Gate 1 and gate 2 reviews before the first push
- [ ] PRs #2588, #2582 and #2583 merged; this PR retargeted to `main`
- [ ] CI green, Copilot threads resolved, squash-merged
