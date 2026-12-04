<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent-environment-kubernetes): provider settings, manifests and kubectl boundary

## Overview

First of three PRs for issue #2507. It adds the opt-in `agent-environment-kubernetes` component with
the foundations of a Kubernetes environment provider: its settings, the namespace and pod manifests,
and the one place kubectl runs. Cluster reads and the namespace delete follow in the second PR; the
provider itself and a conformance run against a local kind cluster in the third.

API surface class 1: in-process EDN.

## Layer

Foundations and the kubectl boundary. Base branch: `main`. Depends on nothing open.

## Motivation

Issue #2507 needs a native environment provider for the agent-environment contract. PR #2457 built a
kubectl-based one, but it is stacked on the agent-worker branches and is over the 600-line PR budget.
These three PRs rebuild it on `main`, one stratum each. Re-reviewing the moved code found one defect
in this part: the pinned-image pattern was anchored with `^` and `$`, and Java's `$` also matches
before a trailing newline, so an image reference ending in a newline passed. It is now anchored with
`\A` and `\z`, as the agent-environment contract's patterns are.

## Changes in Detail

1. `settings`: an explicit cluster context (never kubectl's current one), a digest-pinned image, a
   RuntimeClass and node selector per offered isolation level, ceilings and kubectl deadlines. A
   dedicated kernel must name a RuntimeClass. `settings/failure` returns an `invalid-settings`
   anomaly. Defaults live in `config/agent-environment-kubernetes/provider.edn`.
2. `manifests`: one namespace labelled with tenant, run, task, lease generation and isolation, and one
   pod that runs non-root, mounts no service-account token, uses emptyDir volumes only (each declared
   once and mounted from that list), has a read-only root filesystem, and names the RuntimeClass and
   node selector its isolation level maps to.
3. `boundary/kubectl`: the one place kubectl runs, always with `--context`, `--kubeconfig` when set,
   stdin when given and a deadline. A process that cannot start, or outlives its deadline and is
   killed with its children, becomes an anomaly.
4. `interface`: the settings schema, the shipped defaults and `settings-failure`.
5. Wiring: the agent-environments project, `workspace.edn`, the dev aliases, and the opt-in profile
   test, which keeps the brick out of every default project.

## Design Notes

kubectl, not `phase-opsv`'s HTTP transport, as PR #2457 decided: the provider must exec into the pod
and stream stdin, which needs the API's streaming subprotocol, and kubectl reads kubeconfig as
operators already use it, including exec credential plugins. The cost is a process per call and a
kubectl binary on the controller's host.

The Kubernetes rule (dewey 320) says to switch context with `kubectl config use-context` before
running kubectl. The provider instead passes `--context` on every call, so it never changes the
shared kubeconfig's current context and cannot act on whichever cluster another process selected.
That meets the rule's intent, the right cluster for every call, without the shared mutation.

## Testing Plan

1. Brick tests: settings validation (no context, an unpinned image, a pinned image followed by a
   newline, a dedicated kernel without a RuntimeClass) and the manifests (labels, RuntimeClass and
   node selector, no token, emptyDir only, non-root, every mount a declared volume, the node-default
   runtime omitting the RuntimeClass).
2. `kubectl_boundary_test` in the agent-environments project runs the boundary against real processes
   standing in for kubectl: the argument vector with and without a kubeconfig, stdin, a binary that
   cannot start, and a call past its deadline. No stand-in process is left running after the timeout.
3. A mutation check: with the image pattern ending in `$`, the newline case fails.
4. `poly check`, clj-kondo and stratum-lint are clean; pre-commit passed on every commit.

No CI job runs a cluster, and nothing here is a real EKS or sandboxed-runtime observation.

## Deployment Plan

Nothing deploys. The component is opt-in; no default project depends on it.

## Related Issues/PRs

Issue #2507; parent tracker issue #2439. Rebuilds part of PR #2457, which this series supersedes.

## Checklist

- [x] Settings, manifests and the kubectl boundary, with tests
- [x] Gate 1 and gate 2 reviews before the first push
- [ ] CI green, Copilot threads resolved, squash-merged
