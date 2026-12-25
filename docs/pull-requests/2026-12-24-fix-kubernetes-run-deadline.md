<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(dag-executor): bound a Kubernetes capsule by its run's deadline

## Overview

The Kubernetes executor's `acquire-environment!` now reads the run's
deadline from env-config's `:deadline-ms`, the epoch millisecond the
run must end by:

1. Past the deadline it returns `:timeout`, with catalog text, and
   creates no Job.
2. Before it, the Job's `activeDeadlineSeconds` is cut to the time
   left, rounded up to whole seconds, so it is at least 1. A sooner
   `:resources/timeout-seconds` is kept. This bounds the Job near the
   run's deadline, not at it; the limits are under Changes in Detail.
3. The Job's creation request, the wait for its pod to be ready, and
   the pod observation request each get at most the time left when that
   step starts, and at least 1 ms, since a timeout of 0 can read as no
   bound. So a later step gets only what the earlier ones left. Sooner
   settings are kept; the poll interval is unchanged.

Without `:deadline-ms` nothing changes.

## Motivation

N11 §2.2 says capsules must enforce the task timeout. The OCI executor
does since PR #3332: its keep-alive carries the time left. The
Kubernetes executor set `activeDeadlineSeconds` from the executor's
budget (3600 s by default) and waited up to 120 s for the pod,
whatever was left of the run. A run with five minutes left could start
a Job that runs for an hour.

The run's deadline reaches env-config as `:deadline-ms` from
`runner-preparation/acquire-environment` in PR #3328, the same key
PR #3332 reads.

## Changes in Detail

| File | Change |
|------|--------|
| `kubernetes_run_deadline.clj` (new) | `now-ms`, `ms-left`, `passed-result`, `bounded-resources`, `bounded-config` and `step-config`, the settings for a step that starts now. |
| `kubernetes.clj` | `acquire-environment!` refuses past the deadline, builds the Job from the bounded resources, and gives each step `step-config`'s settings when it starts. |
| `runtime/messages/en-US.edn` | `:kubernetes/deadline-passed`. |
| `kubernetes_run_deadline_test.clj` (new) | Seven tests. |

The Job's `activeDeadlineSeconds` is set from the time left when the
Job is built. Kubernetes counts it from the Job's `status.startTime`,
which the Job controller sets when it starts the Job, and then
terminates the Job's pods. So the Job can run past the run's deadline
by the sum of:

1. The rounding up, under 1 s: 90.5 s left becomes 91.
2. The time from building the Job to the `status.startTime` the
   controller sets: the creation request and the controller's delay.
3. Pod termination, up to the pods' grace period.

A step that starts after the deadline gets 1 ms and fails with its own
timeout error.

## Testing Plan

Run with a temporary `MINIFORGE_HOME`:

1. `kubernetes-run-deadline-test` (new):
   1. `ms-left` reads the deadline; nil without one.
   2. `bounded-resources`: 90.5 s left gives 91 s, 1 ms gives 1 s, a
      60 s timeout is kept, and nothing changes without a deadline.
   3. `bounded-config`: 4 s left cuts each of the three bounds to 4 s
      and keeps the poll interval; a sooner setting is kept; nothing
      changes without a deadline.
   4. `acquire-environment!` with the kubectl steps stubbed: past the
      deadline it returns `:timeout` with the catalog text and runs no
      step; 4 s ahead, the Job gets 3 to 4 s and each step 3 to 4 s;
      without a deadline, 3600 s and the configured bounds.
   5. On a stubbed clock with 4 s left, a creation that takes 3 s and a
      pod wait that takes 0.5 s: the creation gets 4 s, the pod wait 1
      s and the observation 0.5 s.
   6. `bounded-config` with the deadline passed gives 1 ms, not 0.
2. The dag-executor's other Kubernetes test namespaces and
   `executor-test`, unchanged.
3. Mutants: the deadline ignored; the Job's deadline not cut, or
   rounded down; the requests not cut, or only the pod wait cut; every
   step given the first step's bound; no 1 ms floor; and, in source, no
   refusal past the deadline. Each must fail a test above.
4. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.

Results: `kubernetes-run-deadline-test`, the six other Kubernetes
namespaces and `executor-test` ran 77 tests and 478 assertions, with 0
failures and 0 errors. The new tests take 2 ms or less each. All seven
var mutants were caught (10, 4, 2, 7, 5, 2 and 1 failed assertions),
and the source mutant failed 3 assertions. The tests over 100 ms, two
`executor-test` registry tests, are on main and unchanged.

## Deployment Plan

None. Behaviour changes only for an env-config that carries
`:deadline-ms`; PR #3328 adds the caller. The PRs merge in either order.

## Related Issues/PRs

1. PR #3328 (`fix/governed-pipeline-timeout`): the run's deadline, and
   `:deadline-ms` in env-config.
2. PR #3332 (`fix/oci-capsule-time-limit`): the same bound for the OCI
   executor.

## Checklist

- [x] Apache 2.0 header on new files
- [x] User-facing text in the message catalog
- [x] Timeout as data: `:timeout` result, no throw
- [x] `bb lint:stratum-files` passes without warn mode
- [x] clj-kondo clean on changed files
