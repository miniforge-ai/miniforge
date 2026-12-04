<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent-environment-kubernetes): confine file calls to the scratch volumes

## Overview

For issue #2507: the Kubernetes provider's `write-file!` and `read-file` now act only inside the
pod's scratch volumes, `/work` and `/tmp`. A path outside them is refused before any kubectl call;
a path whose symlinks resolve outside them is refused inside the container before anything is read
or written. Both refusals are `:unauthorized`, so the lifecycle receipts them as refused.

API surface class 1: in-process EDN.

## Layer

Adapters: the provider's file calls. Base branch: `feat/agent-environment-kubernetes-provider`,
which is PR #2592; this PR retargets to `main` once the stack below it merges.

## Motivation

Issue #2507 asks that path traversal and symlink escape be rejected before execution or data
movement. Until now a file call ran any absolute path through `sh`: `/etc/...`, `..` segments, and
symlinks a workload planted in `/work` were all followed. The pod's root filesystem is read-only and
the container runs as `nobody`, so writes outside the scratch volumes already failed. Reads did not,
and the contract should not rest on image details.

## Changes in Detail

1. `files` (new):
   1. `scope-refusal`: nil only for a path strictly under a scratch root (taken from the manifests'
      volume list, so the two cannot drift) with no empty, `.` or `..` segment. A root itself and a
      prefix lookalike such as `/workshop/a` are refused.
   2. `scripts`: the read script resolves the path with `readlink -f` and reads it only when the
      result is under a scratch root. The write script creates the parent, resolves it, and when the
      path itself is a symlink resolves its target, writing only when both stay inside. Either exits
      `path-escape-exit` (3) otherwise.
   3. `written` and `read-back`, moved from the provider, map that exit to `path-escapes-scratch`.
2. `provider`: `write-file!` and `read-file` check `scope-refusal` before the UID guard, so a refused
   path makes no cluster call at all.
3. Two message keys: `path-outside-scratch` and `path-escapes-scratch`.

## Design Notes

The lexical check alone cannot see symlinks, and an in-container check alone would still spend a
cluster call on a path that can never be allowed, so both run. A workload can still race the script
by swapping a symlink between the check and the read; that only lets it read files inside its own
container, which it can already read with `exec`, so the check is defense in depth for the contract,
not the tenant boundary. The tenant boundary is the namespace, the pod security context and the
RuntimeClass.

## Testing Plan

1. Brick tests, 32 tests and 109 assertions in the component: every allowed and refused path shape,
   the escape exit mapped to `path-escapes-scratch` for reads and writes, both scripts checking every
   scratch root, and a provider write to `/etc/passwd` and read of `/work/../etc/passwd` refused with
   no kubectl call.
2. `bb test:kind` on a local kind cluster: 5 tests, 23 assertions. The new test plants
   `/work/link -> /etc/hostname` and `/work/etcdir -> /etc` in a running pod; a write and read of
   `/work/out.txt` work; reading `/work/link`, writing `/work/etcdir/planted` and writing `/work/link`
   are all refused in the container. No namespaces were left.
3. Mutation check on kind: with the read script reduced to `cat "$1"`, the symlink read test fails.
4. clj-kondo and stratum-lint are clean; pre-commit passed on every commit.

Local kind evidence only; nothing here is a real EKS observation.

## Deployment Plan

Nothing deploys. The component is opt-in.

## Related Issues/PRs

Issue #2507; parent tracker issue #2439. Depends on PR #2592 and the PRs under it.

## Checklist

- [x] Lexical and in-container scope checks, with brick and kind tests
- [x] Gate 1 and gate 2 reviews before the first push
- [ ] Stack below merged; this PR retargeted to `main`
- [ ] CI green, Copilot threads resolved, squash-merged
