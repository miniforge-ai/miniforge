<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(agent-environment-kubernetes): move the room bootstrap into its own namespace

## Overview

In `provider.clj`, `pod-steps` (stratum 0) called `bootstrap!` (stratum 0). The rule allows a call
within one layer, but the pre-commit hook runs the stratum lint with `--fix` on each fully staged
Clojure file, and the fix places a caller strictly above its callee. Staging any edit to
`provider.clj` therefore moved `pod-steps` to layer 1, `provision` to layer 2 and the provider record
to layer 3. The file then had four layers, and the hook failed with SL003. This PR moves `bootstrap!`,
with the same body, into a new namespace, `room-setup`, so `provider.clj` passes the hook as it stands
and as it is edited. No test changes.

API surface class 1: in-process EDN. Cluster access: unchanged.

## Layer

Provider adapter: `components/agent-environment-kubernetes` (`provider`, new `room-setup`).

## Motivation

The TCP-onto-check-pod follow-up for issue #2511 had to drop a one-line docstring fix to
`provider.clj` because the hook failed on it, and the next PRs for that issue edit the file. The
same-layer call came with the namespace key work (#2866).

## Changes in Detail

1. `room-setup` (new): `bootstrap!`, moved from `provider.clj` with the same body. It creates each of
   `room/resources` in order, stops at the first create that is not ok, and keeps one step per
   create. It is public now, since `provider` calls it from another namespace; its docstring says
   what it creates as well as when it stops. The namespace ends with a REPL `comment` block.
2. `provider`: `pod-steps` calls `room-setup/bootstrap!` with the same arguments, and `provider.clj`
   no longer defines it.

No behavior changes: the same calls, in the same order, with the same arguments and results.

## Design Notes

The Clojure standard (`languages/clojure`, per-file stratified design) treats a fourth layer as the
signal to split a namespace, never to flatten real strata into three, and asks that a `let` binding
that grows past one line become a function. So inlining the loop into `pod-steps` was rejected, and
moving `pod-steps` up a layer cascades into four. `bootstrap!` is a lower stratum of its own, so it
moves to its own namespace. It cannot go into `room`: `manifests` requires `room` and `cluster`
requires `manifests`, so `room` requiring `cluster` would make a cycle. Nothing else called
`bootstrap!`.

## Testing Plan

1. `bb lint:stratum-files` on `provider.clj` and `room_setup.clj`: no rewrite and no finding. Before
   this change it rewrote `provider.clj` to four layers and reported SL003.
2. Unit: every `agent-environment-kubernetes` and `agent-environment` test namespace. `room_test`
   provisions keyed environments through `pod-steps` and `bootstrap!`, including a create that fails
   partway through the room's resources.

## Deployment Plan

Nothing to deploy.

## Related Issues/PRs

Issue #2511. Follows #2866, which added the room bootstrap.

## Checklist

- [x] Stratum lint passes without an override
- [x] Unit tests
- [ ] CI green, Copilot threads resolved, squash-merged
