<!--
  Title: Miniforge.ai
  Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
  Licensed under the Apache License, Version 2.0. See LICENSE in the repo root.
-->

# PR: the worker egress policy reads its namespace where it can

## Overview

The admission policy `miniforge-agent-environment-worker-egress` refused every
NetworkPolicy in an environment but the hosted worker's own. This PR has it judge only
the ones it is for. API surface class 1: in-process functions and EDN values.

## Motivation

The policy is for the worker's NetworkPolicy, and for any in a namespace placed for a
hosted worker. A match condition said so, by reading `namespaceObject`. Kubernetes gives
a match condition no `namespaceObject`, so reading it is an error. The policy fails
closed, so the error refused the request. #3133 added it.

It broke keyed rooms: the provider's own `miniforge-room` and `miniforge-api` policies
were refused, so no room got its key. It also refused an administrator's policy in an
ordinary environment. The worker's own policy was admitted, as its name settles the
condition first.

It was found by running `bb test:kind` for #3213.

## Layer

Infrastructure: one admission policy that `install-access!` applies.

## Changes in Detail

1. `provider-rbac.yaml`: the condition is now a policy variable, `worker`. A variable is
   given `namespaceObject`. Both rules hold where `worker` is false. Its expression is
   the one the match condition had.
2. `access_test.clj`: no match condition in the manifest may read `namespaceObject`.
3. `room_key_test.clj`, a kind test: it expected the refusal's words from before #3133.

What the provider may name its policies is unchanged. The policy
`miniforge-agent-environment-provider` allows it `miniforge-worker`, and in a keyed room
`miniforge-room` and `miniforge-api`.

## Testing Plan

1. On a kind cluster (Kubernetes 1.37), with main's policy:
   1. `room-key-test` failed: the provider's `room-network` step was refused.
   2. Two tests of `http-checks-test` failed, as each applies an administrator's policy.
2. On the same version, with this change:
   1. `http-checks-test`, `egress-envelope-test`, `room-key-test` and `room-policy-test`
      pass.
   2. `room-key-test` first failed on the refusal's words, which item 3 of the changes
      corrects. It was given a Linux `kubectl`, which it needs, through
      `MINIFORGE_ROOM_TEST_KUBECTL`.
   3. `egress-envelope-test` failed once, in its half with no envelope: the sandbox
      reached nothing. Three clusters were sharing a small VM, and that cluster's API
      server was failing its health checks. It passed when run again with two clusters.
3. By hand on that cluster, with this change and worker destinations installed:
   1. In a namespace the provider placed for a hosted worker, the policy the provider
      builds was created by its account. The provider's own check then found it the only
      policy there, as built.
   2. Beside it, a second policy was refused, from the administrator and from the
      provider. So was widening it in place.
   3. The worker's policy was refused with a destination not installed, with another
      placement's id, from the administrator, and in an ordinary environment.
   4. An administrator's policy in an ordinary environment was admitted.
4. The API server reports no type warning for this policy.
5. The unit test fails on main's manifest.
6. Not run: a hosted worker's pod under its policy. `worker-egress-test` needs a native
   cluster with a dedicated runtime, and does nothing on kind.

## Deployment Plan

A cluster gets the change when `install-access!` next runs on it. That replaces the
policy in place.

## Related Issues/PRs

1. #3133: added the policy.
2. #3213: its cluster run found this.
3. #2734: the issue both are part of.

## Checklist

- [x] Added or updated tests.
- [x] No default behavior changes beyond the fix.
