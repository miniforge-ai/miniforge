<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent-environment-kubernetes): declared services and a bounded acquire

## Overview

For issue #2507: the readiness row. An operator can declare services (a database, a cache) that every
environment's pod runs beside the workload, each with a readiness probe. An acquire now waits, up to a
bound, until the workload and every declared service report ready, and fails with a step naming each
service that did not. A created pod or a Running phase alone never counts as ready.

API surface class 1: in-process EDN.

## Layer

Adapters: the Kubernetes provider. Base branch: `main`. The agent-environment contract does not change.

## Motivation

Before this change, `provision!` created the namespace and pod and returned at once. Readiness looked
only at the workload pod's Ready condition, through a later `observe`, and nothing bounded the wait:
a caller had to poll. There was no way to declare the services a workload needs, so a service that
never became healthy could not fail the acquire.

## Changes in Detail

1. Settings:
   1. `:kubernetes/services`, optional: each service has a name, a digest-pinned image, an optional
      command and environment variables (names Kubernetes accepts on every version), limits, and a
      required readiness probe (`:probe/exec`, a command, or `:probe/tcp-port`). A name must differ from the workload
      container's, fit its
      `/tmp` volume's name, and be unique.
   2. `:kubernetes/ready-timeout-seconds`, default 180: how long an acquire waits.
   3. `:kubernetes/probe-period-seconds` (default 2) and `:kubernetes/probe-timeout-seconds`
      (default 5): every service probe's timing.
2. Manifests: each service is a container after the workload, with the workload's security context,
   its own emptyDir at `/tmp`, its limits, and its readiness probe.
3. New namespace `readiness`, pure:
   1. `steps`: `:step/workload-ready` (the workload container ready, on the isolation level's
      RuntimeClass with its label), one `:service-ready/<name>` step per declared service, then
      `:step/pod-ready` for the pod's Ready condition.
   2. `ready?`: the pod's Ready condition, its placement, and the workload's and every declared
      service's container ready.
4. `cluster`: `pod-state` also returns each container's readiness by name; `await-ready!` runs
   `kubectl wait --for=condition=Ready` with the timeout; `created-outcome` moves here from the
   provider. New namespace `step` owns the step map that the provider and `readiness` build.
5. `provision!`: once the pod is created, waits up to the ready timeout, reads the pod, and appends
   the readiness steps. The whole acquire runs under one deadline, the ready timeout plus one
   command timeout from its start, and each kubectl call gets what is left of it; a release does
   the same on the delete timeout. The kubectl boundary refuses a call whose operation deadline
   has passed (`operation-deadline-passed`) without starting kubectl. `observe` requires every
   declared service ready.
6. A call that never started (deadline passed, or kubectl could not start) counts as failed, not
   uncertain, for a create, the release delete and cancel: nothing reached the API server. The
   boundary now tags a start failure `kubectl-unavailable`, as the tests already assumed.
7. `profile-hash` covers the declared services, in name order, and the probe timing, when services
   are declared.

## Design Notes

Services live in the provider settings, not the request. The operator pins them, the caller cannot
choose them, and the contract is unchanged. They are in the profile hash, so changing them refuses
exec and file calls on environments made before the change, as a changed image already does. With no
services the hash is the same as before, so existing environments stay current.

Services run as containers in the environment's one pod rather than as their own pods. They reach
the workload on localhost, and no Service objects, extra RBAC or network policy are needed. Exec, file
calls and cancel name the workload container, and without a shared process namespace cancel's
process table holds only the workload's processes, so a cancel leaves services running until release.

The wait is in `provision!` because the controller already handles a failed provision step. It
receipts the acquire, cleans the environment up at once, and returns `provisioning-failed`
(`lifecycle/provisioning`). The step names in the receipt say which service was not ready.
`kubectl wait`'s exit is not trusted: the steps come from reading the pod afterwards, and a pod that
cannot be read fails them all.

One kubectl runner serves the whole acquire, so the per-operation `--server` pin from #2631 holds
across the wait. The acquire is bounded as a whole: by default it ends within 300 seconds (180 for
the wait, 120 for every other call together), and a release within 240. Keep those sums under the
controller's claim TTL (15 minutes by default), or the reservation can be reconciled while the
operation is still running.

Copilot's first review found two gaps, both fixed. An admission-injected readiness gate can hold the
pod's Ready condition false while every container is ready; the acquire then counted every step
applied, so `:step/pod-ready` now checks the condition too. And the probe timing shapes the pod but
was not in the hash; it is now, when services are declared.

Copilot's second review found two more, both fixed. Each kubectl call of the acquire got a fresh
extended timeout, so the acquire as a whole could outlast the claim TTL; it now has one deadline,
and so does a release. And `ready?` did not require the workload container, so a pod holding only
the services could pass as ready; it now does.

Copilot's third review flagged that a create refused at the deadline would leave the reservation
`cleanup-uncertain` although nothing was sent; such calls now count as failed.

Limits of this change:

1. A service whose container exits is found only at the bound: the pod's restart policy is `Never`,
   and `kubectl wait` watches one condition.
2. Service limits are the operator's; the request's limits and `:kubernetes/max-limits` cover the
   workload container only.
3. Environment variables appear in the pod spec, and their hash in the namespace's profile
   annotation. Do not put secrets in them; Secret references are not supported yet.

## Testing Plan

1. `provider_test`:
   1. A step per declared service, all applied when every container is ready.
   2. Only the stuck service's step failed when it never passes its probe.
   3. The workload step failed off the mapped RuntimeClass.
   4. Every readiness step failed for a Running pod with no container statuses or an unreadable pod;
      only the pod step failed when a readiness gate holds the pod not Ready.
   5. The wait's arguments and deadline.
   6. `observe` not ready while a declared service's container is not ready or not listed, even with
      the pod Ready.
2. `manifests_test`: service containers in order, both probe kinds, command and sorted environment
   variables, the workload's security context, a `/tmp` per service.
3. `settings_test`: names (the workload's, duplicates, too long), environment variable names
   Kubernetes refuses, an unpinned image, a missing probe,
   and a probe naming both a command and a port are invalid; so are settings missing the ready
   timeout or either probe timing.
4. `handle_test`: the hash is unchanged with no services or an empty list, ignores service order, and
   changes with a service added or its image, probe or variable changed, and with the probe timing
   only when services are declared.
5. `cluster_test`: container readiness by name, and none for an unread pod.
6. Component suite: 57 tests, 293 assertions; the kubectl boundary test: 10 tests, 25 assertions.
   Mutations, each caught by the tests named:
   1. `observe` ignoring services: `test-observe-requires-every-declared-service`;
   2. a service step always applied, or the workload step ignoring placement, or no readiness
      steps: `test-an-acquire-waits-for-every-declared-service`;
   3. no wait before the read, or a deadline not covering it:
      `test-the-acquire-wait-is-bounded-by-the-ready-timeout`;
   4. the hash ignoring services or keeping declared order: `test-the-profile-hash-covers-what-shapes-the-pod`;
   5. no readiness probe, probe timing not from settings, or services sharing one `/tmp`:
      `test-each-declared-service-is-a-probed-container-with-its-own-tmp`;
   6. container readiness ignoring `ready`: `test-a-pod-is-ready-only-on-its-ready-condition` and
      two provider tests;
   7. duplicate names allowed: `test-declared-services-are-pinned-probed-and-distinct`;
   8. no pod step: `test-an-acquire-waits-for-every-declared-service`; the hash ignoring probe timing:
      `test-the-profile-hash-covers-what-shapes-the-pod`;
   9. no operation deadline: `test-an-acquire-and-a-release-each-end-within-one-deadline`; the
      boundary ignoring it: `test-a-call-gets-only-what-is-left-of-its-operations-deadline`;
      `ready?` ignoring the workload: `test-observe-requires-every-declared-service`;
   10. a never-started create, delete or cancel counted uncertain: `test-a-create-that-never-started-failed`,
       `test-a-delete-that-never-started-is-failed`, `test-cancel-is-applied-only-when-nothing-is-left-running`.
7. `bb test:kind` on a local kind cluster (Kubernetes v1.37.0, kubectl v1.35.0, podman provider):
   9 tests, 71 assertions, no namespaces left. The new test acquires with a service whose probe
   passes once it starts, and sees every step applied, the environment ready, the service's `/tmp`
   absent from the workload, and the environment still ready after a cancel. It then acquires with
   a second service whose probe never passes and a 15-second bound, and sees: that service's step
   failed, the acquire returned after the whole bound, the container running, the environment not
   ready, and the release applied.
8. clj-kondo and stratum-lint are clean.

## Deployment Plan

Nothing deploys. The component is opt-in. An acquire now takes as long as the pod takes to become
ready, up to the ready timeout. Settings built over `default-settings` get the three new keys from
the shipped defaults. Settings written in full must add `:kubernetes/ready-timeout-seconds`,
`:kubernetes/probe-period-seconds` and `:kubernetes/probe-timeout-seconds`; without any one of them
`create-provider` returns `invalid-settings` (`test-the-new-timing-settings-are-required`).

## Related Issues/PRs

Issue #2507; parent tracker issue #2439; builds on #2631.

## Checklist

- [x] Declared services with required readiness probes, in the profile hash
- [x] Acquire waits up to a bound and fails with a step naming each service that was not ready
- [x] Observe requires every declared service
- [x] Unit tests, mutations and a kind test
- [x] Copilot round 1: pod Ready condition at acquire; probe timing in the hash
- [x] Copilot round 2: one deadline per acquire and release; `ready?` requires the workload
- [x] Copilot round 3: a call that never started counts as failed
- [x] Copilot round 4: environment variable names checked in settings; the near-deadline test
      shows the cut
- [x] Gate 1 and gate 2 reviews before the first push
- [ ] CI green, Copilot threads resolved, squash-merged
