<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test(agent-environment-kubernetes): conformance on a local kind cluster

## Overview

For issue #2507: a `bb test:kind` task that runs the Kubernetes provider against a real local kind
cluster, and the kind test it runs. Split out of PR #2592 to keep that PR under the 600-line budget.

API surface class 1: in-process EDN (tests only).

## Layer

Tests and tooling. Base branch: `feat/agent-environment-kubernetes-provider`, which is PR #2592;
this PR retargets to `main` once the stack below it merges.

## Motivation

The provider's scripted tests show what it sends to kubectl, not what a cluster does with it. The
contract's conformance suite, the RuntimeClass refusal, UID-bound deletes and cancel all need a real
API server. CI runs no cluster, so this is a manual task, kept out of CI's integration run.

## Changes in Detail

1. `bb test:kind` runs `projects/agent-environments/kind`, a test root outside the one
   `bb test:integration` discovers, under a new `:kind` alias of the agent-environments project.
2. `test_runner_test` pins that CI's integration run discovers none of those tests, and that the new
   launcher sanitizes git's environment like the others.
3. `kind_conformance_test`, from PR #2465. It refuses any context not named `kind-*` and any run
   without a dedicated kubeconfig file, so it never reaches a shared cluster; unconfigured, it
   fails. It covers:
   1. the full contract conformance suite;
   2. a dedicated-kernel request refused at preflight, and the API refusing a pod whose RuntimeClass
      is absent;
   3. a namespace recreated under the same name, then released under the old UID: the newcomer
      stays;
   4. cancel with a workload orphan reparented to PID 1 and a process named `w) Z x`: both running
      before, both stopped after. A killed orphan stays a zombie under the keep-alive, so the test
      reads each process's state rather than trusting `kill -0`.

## Testing Plan

1. `bb test:kind` against a local kind cluster (Kubernetes v1.37.0, kubectl v1.35.0, podman
   provider): 5 tests, 22 assertions, about six minutes; no namespaces left behind.
2. On kind, the cancel test fails with the old cancel script that spared PPID-1 processes by name and
   split `stat` on whitespace.
3. `test_runner_test` passes; clj-kondo and stratum-lint are clean; pre-commit passed on every commit.

To run it:

```bash
kind create cluster --name mf-ae --kubeconfig /tmp/mf-ae.kubeconfig
MINIFORGE_KIND_CONTEXT=kind-mf-ae MINIFORGE_KIND_KUBECONFIG=/tmp/mf-ae.kubeconfig bb test:kind
```

## Deployment Plan

Nothing deploys. A manual test task; no CI job runs a cluster.

## Related Issues/PRs

Issue #2507; parent tracker issue #2439. Depends on PR #2592. Supersedes PR #2465.

## Checklist

- [x] Kind runner and test, kept out of CI's integration run
- [x] Gate 1 and gate 2 reviews before the first push
- [ ] Stack below merged; this PR retargeted to `main`
- [ ] CI green, Copilot threads resolved, squash-merged
