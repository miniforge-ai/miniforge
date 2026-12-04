<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent-environment-kubernetes): Kubernetes provider for the environment contract

## Overview

Third PR for issue #2507. It implements the agent-environment provider protocol on Kubernetes over
the settings, manifests, kubectl boundary, cluster reads and UID-bound delete from the first two
PRs. The next PR adds `bb test:kind` and its conformance test against a real local cluster.
That split keeps this PR under the 600-line budget.

API surface class 1: in-process EDN.

## Layer

Adapters: the provider. Base branch: `feat/agent-environment-kubernetes-cluster-reads`, which is
PR #2583; this PR retargets to `main` once PRs #2588, #2582 and #2583 merge.

## Motivation

Issue #2507 asks for a native environment provider that acquires, inspects, executes in, copies
to and from, and releases a guarded tenant namespace. Durable leases govern these operations. The lease ledger and its
reconcile and cleanup paths are already on `main`; this is the provider they drive. It is rebuilt
from PR #2457 with these changes found while re-reviewing that code:

1. When a namespace cannot be read, the UID guard returns that read's anomaly instead of `target-missing`.
   It refuses a target with no UID even when the name is absent. Both sides nil used to compare equal.
2. `observe` returns that anomaly instead of an absent namespace, so reconcile and cleanup never
   read an API outage as "nothing exists". The lifecycle already handles an anomaly from `observe`:
   reconcile leaves the entry as it is, cleanup records nothing as verified.
3. A pod create whose answer was lost is `:outcome/uncertain`, not `:outcome/failed`; only an API
   refusal is failed.
4. Release always deletes under the target UID through `release/delete-namespace!`, and a target
   with no UID deletes nothing by name.

Copilot's first review found six more, fixed here:

1. A namespace create whose answer was lost, followed by an absent read, was `failed`.
   The request may still commit afterwards. It is now `uncertain` unless the API refused it, so the
   lifecycle keeps the reservation for reconcile instead of releasing it.
2. Readiness took the isolation level from the pod's own label.
   A replacement pod labelled for the shared kernel, without the RuntimeClass, passed in a namespace provisioned for a
   dedicated kernel.
   Readiness now takes the level from the namespace's label, set at provision. That level must be mapped in the settings.
   The pod's label and RuntimeClass must match that mapping.
3. Cancel spared any `sleep` whose parent was PID 1, which a workload orphan also is. The shipped
   keep-alive is now one process with no children (`tail -f /dev/null`). Cancel spares only
   PID 1, its own shell and that shell's children, and zombies.
4. Cancel read `/proc/PID/stat` by splitting on whitespace, so a process named `w) Z x` read as a
   zombie and was spared. The status is now read past the last `)`.
5. The UID check and the call it guards are separate requests.
   A namespace recreated in between would have received the call.
   The workload pod is now named `workload-<namespace UID>`, and every call names that pod.
   A call meant for an old namespace therefore finds no pod in a new one.
6. A cancel whose exec was sent but whose answer was lost (a timeout or interrupt) was `failed`. It is
   now `uncertain`; only a refusal before dispatch or a kubectl error is `failed`.

Copilot's next review found two more, fixed here:

1. Cancel read only the first line of `/proc/PID/stat`, and a process name may hold a newline. A
   process with a newline after `w) Z x` read as a zombie and survived the cancel. The
   status is now read whole. In the pinned busybox image the old script exited 0 with that process
   still running; the new one stopped it. The kind regression lands with the kind runner PR.
2. A merge left most of the namespace-identity test outside its `deftest`, so those assertions ran
   at load time and were not counted. They are back inside it.

Its review of that fix found one it had missed. The write script took the parent with
`$(dirname "$1")`, which drops a trailing newline, so `/work/reports`, a newline, then
`/result.txt` created `/work/reports` and the write failed. The parent is now cut with `${1%/*}`.
In the pinned busybox image the old script made the wrong directory and exited 1; the new one wrote
the exact path.

The review after that found one more: cancel spared any process in state `Z`.
A thread-group leader whose main thread exits shows `Z` while its other threads keep running.
A workload could therefore survive a cancel reported applied. A zombie is now spared only when every thread under its
`task` directory is a zombie. One whose threads cannot be listed is signalled.
Remaining listed after the wait makes the cancel `uncertain`. The script takes the process-table root as its first
argument, always `/proc` in production. This is an argument, never the environment the image sets.
The project test `cancel_script_test` runs the shipped script over a fake table.
A zombie leader with a live thread and one with no task directory both count as still running.
A fully exited group and the keep-alive alone do not. Sparing every zombie, as before, fails two of its assertions. The
same cases pass in the pinned busybox image.

Its next review asked for a closer look at two more, both fixed here:

1. A listed process or thread whose status could not be read was skipped as if gone.
   A zombie leader whose live thread's status was unreadable could therefore be spared. Only an entry that is
   no longer listed is now treated as gone; one still listed counts as running. Two cases in
   `cancel_script_test` pin it and fail without the change.
2. A namespace deleted and recreated under its name between the namespace create and the pod
   create would receive the pod, where nothing removes it. The pod now carries an owner reference
   to the namespace UID it was made for. On kind, a pod owned by a replaced namespace's old UID
   was garbage-collected within three seconds, and one owned by the current UID stayed.

## Changes in Detail

1. `provider`: `KubernetesProvider` implements `EnvironmentProvider`:
   1. `capabilities`: the isolation levels the settings map, and the ceilings.
   2. `probe`: API readiness, the RuntimeClass when the level names one, and nodes matching its
      selector. No fallback to the node default.
   3. `provision!`: the namespace, then the pod; a refused pod is a partial provision the lifecycle
      cleans up.
   4. `observe`: the namespace UID and labelled generation; ready only when the pod is Ready on the
      RuntimeClass its isolation label maps to.
   5. `exec!`, `write-file!`, `read-file`, `cancel!`: run in the UID-named workload pod only while
      the namespace carries the target UID. Cancel signals every process but PID 1 and its own, and
      is applied only when nothing else is left running.
   6. `deprovision!`: the UID-bound delete, with a runner deadline that covers its wait.
2. `cluster`: `exec`, `create!` and `runtime-class?`, the calls only the provider makes; `exec` and
   `pod-state` name the pod; the namespace read also returns its isolation label.
3. `manifests`: `pod-name` derives the pod's name from the namespace UID. The default keep-alive is
   `tail -f /dev/null`.
4. `interface`: `create-provider` (returns the `invalid-settings` anomaly for bad settings) and
   `kubectl-run`, the default runner, for callers that wrap it.

## Known limits

`tail` at PID 1 does not reap, so a workload process orphaned and then exited stays a zombie until
the pod ends. A zombie holds a process-table entry, nothing else; cancel spares zombies, since they
run nothing. A keep-alive that reaps would have to be an init that starts a child, which cancel
could no longer tell apart from workload processes.

## Testing Plan

1. Brick tests against a scripted kubectl: 32 tests and 98 assertions in the component.
   They cover settings refusal at creation, preflight reasons and offered isolation.
   Provision cases cover applied, refused-pod partial, refused-namespace failed, and lost-create uncertain even when the
   name later reads absent.
   A lost pod create is uncertain. Failed file commands keep their path and output.
   Cancel cases distinguish a lost answer (uncertain) from refusal before dispatch (failed).
   `observe` reports the generation and an anomaly for an unreadable namespace.
   Readiness requires the namespace's own mapped isolation. Weaker replacement labels, missing RuntimeClasses, and
   unlabelled or unmapped namespaces are not ready.
   Calls target the UID-named pod. Recreated namespaces, unreadable namespaces and targets without UIDs refuse calls
   without exec.
   Release sends no delete for a target without a UID.
2. Mutation checks each fail their named tests. These remove the guard's UID check or release's UID check.
   Other mutations treat an unreadable namespace as empty or a lost pod create as failed.
   On kind, they restore the old cancel script, which spared PPID-1 processes by name and split `stat` on whitespace.
3. The next PR's `bb test:kind` uses a local kind cluster (Kubernetes v1.37.0, kubectl v1.35.0, podman provider).
   Its 5 tests and 22 assertions take about six minutes. They were rerun on final code after each stack change:
   1. the full conformance suite, every check passed, the cleanup and partial-provisioning checks
      included;
   2. a dedicated-kernel request refused at preflight, and the API refusing a pod whose RuntimeClass
      is absent, so nothing runs on the node default;
   3. a namespace recreated under the same name, then released under the old UID: the release reports
      the old one gone and the newcomer still exists;
   4. Cancel a workload orphan reparented to PID 1 and a process named `w) Z x`.
      Both run before, both stop after, and cancel is applied. A killed orphan stays a zombie under the keep-alive,
      so the test reads each process's state rather than trusting `kill -0`.

   No namespaces were left behind.
4. `opt_in_profile_test` passes; `poly check`, clj-kondo and stratum-lint are clean; pre-commit
   passed on every commit.

Not verified: a real EKS cluster, Nitro Sandbox or any sandboxed RuntimeClass. Everything here is
scripted or local kind evidence and stays unqualified for the pilot.

## Deployment Plan

Nothing deploys. The component is opt-in; no default project depends on it.

## Related Issues/PRs

Issue #2507; parent tracker issue #2439. Depends on PRs #2588, #2582 and #2583. Supersedes PR #2457 and
PR #2465. Follow-ups under issue #2507 include path and symlink scoping for file calls, plus declared-service readiness
with a bounded wait.
They also cover cluster/profile binding, the lease-holder principal, and grant rechecks before provider dispatch.

## Checklist

- [x] Provider implementing the environment protocol, with tests
- [x] Conformance suite passing on kind
- [x] Gate 1 and gate 2 reviews before the first push
- [x] Copilot round 1: six findings fixed
- [ ] PRs #2588, #2582 and #2583 merged; this PR retargeted to `main`
- [ ] CI green, Copilot threads resolved, squash-merged
