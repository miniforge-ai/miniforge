<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent-environment-kubernetes): confine the namespace key's role

## Overview

Install the unbound role and admission policies for a repository's deployment tool.
The provider continues to refuse keyed requests until it can issue and revoke a key.

## Layer

Kubernetes provider installation and its real-cluster tests, based on main after #2838.

## Motivation

The repository needs to manage a stack in one namespace. A Deployment or Job can create
pods through a controller running under its own identity. Checking only the caller
who submitted the template would leave those pods outside the room's restrictions.

## Changes in Detail

- The room role can manage Deployments, Jobs, Services and ConfigMaps and observe progress.
  It has no direct pod writes, exec, Secrets, account, token, RBAC or network policy rights.
- In managed namespaces labelled `miniforge.ai/namespace-key=true`, admission checks the
  resulting application pods. They use the default account without credentials, pinned
  images, node-default placement and emptyDir or ConfigMap volumes. Restricted Pod Security
  remains required. Admission also rejects host namespaces and container privilege
  when Pod Security exempts the controller. The provider and its installation probe retain their own pod checks.
- Room Services must select pods and use ClusterIP. The room account cannot replace
  the root CA ConfigMap. The installer tests a forbidden Service and token mount by
  server-side dry run before granting provider access.

## Testing Plan

Run the provider tests, then the room policy namespace under `bb test:native` on a disposable
cluster. Check a permitted pod and Service, forbidden credentials and placement, an external
Service, the trust bundle, cross-namespace reads and prohibited API verbs. Exercise both
ConfigMap input paths and rejected tags, hooks and secret inputs. As the key, submit a
Deployment and a Job, wait for availability and completion, and confirm that a Deployment
requesting a token reports ReplicaFailure from room pod admission. Reject key-supplied
finalizers on all four writable kinds and both pod templates. Preserve controller
finalizers and wait for namespace deletion within the configured cleanup timeout.

## Deployment Plan

Run `install-access!` on the target cluster before enabling keyed environments. The role
has no binding on installation. Do not label a namespace or bind the role manually on a
shared cluster. Remove any room bindings before rolling back the policies.

## Related Issues/PRs

Part of #2511, following #2838. Key issuance, revocation, quota and network rules follow
separately. Two concurrent Tilt runs remain a separate acceptance check.

## Checklist

- [x] Keep the new role unbound on installation.
- [x] Exercise installation and the refusal paths in the provider suite.
- [x] Verify admission and authorization on disposable K3s. All 23 assertions passed
  in the [cluster step](https://github.com/miniforge-ai/miniforge/actions/runs/49055611200/job/150894818634).
  The later lint step lacked access to its private dependency. The pinned linter passed locally.
- [x] Recheck with real controllers, tenant finalizers and confirmed deletion in the
  [expanded cluster step](https://github.com/miniforge-ai/miniforge/actions/runs/49059630572/job/150907883660).
