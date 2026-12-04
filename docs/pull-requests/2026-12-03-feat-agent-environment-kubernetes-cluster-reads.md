<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent-environment-kubernetes): cluster reads and a UID-bound namespace delete

## Overview

Second of three PRs for issue #2507. It adds the Kubernetes provider's cluster reads and the
namespace delete, over the kubectl port from the first PR. A namespace read never takes an
unanswered call as absence, and the delete only removes the namespace it was given. The provider
itself and a conformance run against a local kind cluster follow in the third PR.

API surface class 1: in-process EDN.

## Layer

Adapters: cluster calls as data. Base branch: `feat/agent-environment-kubernetes-settings`, which
is PR #2582; this PR retargets to `main` once that merges.

## Motivation

These parts come from PR #2457, rebuilt on `main`. Re-reviewing them found two defects, fixed here:

1. Reading a namespace's identity returned nil for any failed read, so an unreachable API server
   looked the same as an absent namespace. The lifecycle's reconcile treats an absent namespace as
   "nothing was created" and releases the reservation. This would orphan a namespace that still
   exists. Its cleanup check reads "absent" as verified gone. The read now returns an anomaly for any
   failed read.
2. The namespace was deleted by name after a separate UID check. A namespace recreated under the same
   name between the two calls would have been deleted as the old one. The delete now carries the UID
   as an API precondition, so the server refuses it for any other UID.

Copilot's first review found two more, fixed here:

1. Absence was read from `(NotFound)` in kubectl's error text, which a credential helper's own
   failure could print while the namespace still exists. The read now passes `--ignore-not-found`
   and takes absence only from a successful read that printed nothing. Every failed read is
   unreadable, whatever its error text says.
2. A refused delete followed by an unreadable namespace was `failed`. It is now `failed` only when
   a read afterwards shows the UID still there, and otherwise `uncertain`.

## Changes in Detail

1. `cluster`:
   1. `namespace-identity`: the UID and labelled lease generation. `absent` only when a read with
      `--ignore-not-found` succeeded and printed nothing. Any failed read becomes a `cluster-read-failed`
      anomaly (or the runner's own anomaly, such as a timeout).
   2. `pod-state`: ready only on the pod's Ready condition, never on its Running phase; a pod that
      cannot be read is not ready.
   3. `refused?`, `parsed`, `eligible-nodes?`: kubectl results read as data.
2. `release/delete-namespace!`: `kubectl delete --raw /api/v1/namespaces/NAME -f -` with a
   `DeleteOptions` body whose precondition is the UID, then `kubectl wait --for=delete`, then a read.
   Applied once a read shows the name no longer carries the UID (absent, or recreated under
   another). Failed when the API refused the delete and a read shows the UID still there.
   Otherwise uncertain, including when the read afterwards fails. The caller's runner must allow the wait its
   full timeout.
3. `cluster-read-failed` joins the message catalog; test fixtures gain a scripted kubectl.

## Design Notes

kubectl has no flag for delete preconditions, hence the raw delete with a body on stdin. Checked by
hand on a kind cluster (Kubernetes v1.37.0, kubectl v1.35.0):

1. A wrong UID in the precondition: `Error from server (Conflict) ... Precondition failed`, exit 1,
   and the namespace stays Active.
2. The right UID: exit 0; `kubectl wait --for=delete` exits 0; the namespace then reads NotFound.
3. `wait --for=delete` on an absent namespace exits 0.
4. A raw delete of an absent namespace answers NotFound, exit 1.
5. `get namespace NAME -o json --ignore-not-found=true` prints nothing and exits 0 for an absent
   namespace, and prints the object for a present one.

The outcome never rests on the wait's exit: it comes from reading the namespace afterwards. A
precondition conflict reads as applied, because the name then carries another UID.
The namespace that was provisioned is gone, and the newcomer was not touched.

## Testing Plan

1. Brick tests against a scripted kubectl: 18 tests and 55 assertions with the first PR's.
   Namespace identity is three-valued. Unreachable APIs, timed-out calls and failed reads whose error text says NotFound
   are never absent.
   Cases also cover a missing generation label, refusals versus lost answers, Ready-condition readiness, and eligible nodes.
   Delete cases check the precondition and call order. An absent or recreated namespace is applied.
   A timed-out wait or unreadable follow-up is uncertain. Refusal with the UID still seen fails without awaiting.
   Refusal followed by an unreadable result is uncertain. A precondition conflict is applied without a wait.
2. Mutation checks each fail their named tests. Ignoring a failed read in `gone?` fails the release test.
   Taking any failed read as absent fails cluster and release tests. Taking `(NotFound)` error text as absent fails the
   cluster test.
   Taking a refusal alone as failed fails the release test.
3. The precondition delete checked on kind, as above.
4. `poly check`, clj-kondo and stratum-lint are clean; pre-commit passed on every commit.

Scripted and local kind checks only; nothing here is a real EKS or sandboxed-runtime observation.

## Deployment Plan

Nothing deploys. The component is opt-in; no default project depends on it.

## Related Issues/PRs

Issue #2507; parent tracker issue #2439. Depends on PR #2582. Rebuilds part of PR #2457, which this
series supersedes.

## Checklist

- [x] Cluster reads distinguish absent from unreadable, with tests
- [x] Namespace delete bound to its UID, checked on kind
- [x] Gate 1 and gate 2 reviews before the first push
- [x] Copilot round 1: two findings fixed
- [ ] PR #2582 merged; this PR retargeted to `main`
- [ ] CI green, Copilot threads resolved, squash-merged
