<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent-environment-kubernetes): environment UID and profile hash

## Overview

For issue #2507, the first of two PRs that bind Kubernetes environment handles to their cluster
and profile. This one adds the pure `handle` namespace: the cluster-qualified environment UID and
the provider profile hash. The stacked PR, branch `feat/agent-environment-kubernetes-binding`,
makes the provider use them; nothing calls them until it merges.

API surface class 1: in-process EDN.

## Layer

Foundations: pure functions, no I/O. Base branch: `main`.

## Motivation

The binding work comes to about 660 reportable lines, over the 600-line PR budget. Following
pr-layering (722), the pure vocabulary lands first so the provider change can be reviewed on its
own.

## Changes in Detail

1. `environment-uid` and `parts`: an environment UID is `<cluster UID>/<namespace UID>`, where the
   cluster UID is that of the cluster's `kube-system` namespace (`cluster-namespace`). `parts`
   returns nil for a UID that names no cluster: nil, empty, a bare namespace UID, or one with an
   empty or extra part.
2. `profile-hash`: SHA-256 of what shapes the pod at an isolation level (the image, the
   keep-alive command, that level's RuntimeClass and node selector) as JSON with sorted keys, so
   the settings file's key order and the caller's printer settings cannot change it. Nil for an
   unmapped level.
3. `current-profile?`: whether a namespace identity records the hash its isolation level has now.
4. `profile-annotation`: the namespace annotation that will hold the hash (too long for a label).
5. Fixtures: `cluster-uid` and `stale-profile`.

## Design Notes

The hash uses cheshire JSON over sorted maps and `MessageDigest` rather than the content-hash
component, whose canonical EDN is printed under the calling thread's printer bindings; the
agent-environment ledger wraps it in fixed bindings for that reason. JSON output does not depend
on them.

The profile leaves out timeouts, ceilings, the context, and other isolation levels' mappings, so
changing one level does not retire environments of another. Design rationale for the cluster UID
is in the stacked PR's doc.

## Testing Plan

1. `handle_test`: 3 tests, 19 assertions: UIDs round-trip and malformed ones name no cluster; the
   hash ignores node-selector key order, call timeouts and the other level, and changes with the
   image, keep-alive, RuntimeClass and node selector; `current-profile?` cases.
2. Mutations caught: an unsorted node selector, and the image left out of the hash.
3. clj-kondo and stratum-lint are clean; pre-commit passed.

## Deployment Plan

Nothing deploys; nothing calls the namespace until the stacked PR merges.

## Related Issues/PRs

Issue #2507; parent tracker issue #2439; stacked PR on branch
`feat/agent-environment-kubernetes-binding`.

## Checklist

- [x] Pure handle vocabulary with tests and mutations
- [x] Gate 1 and gate 2 reviews before the first push
- [ ] CI green, Copilot threads resolved, squash-merged
