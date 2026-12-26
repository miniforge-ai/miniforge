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
2. Before it, the Job's `activeDeadlineSeconds` is the time left,
   rounded up to whole seconds, so it is at least 1. A
   `:resources/timeout-seconds` someone set, the task's own or the one
   in the operator's executor config, gives the Job that instead when it
   is sooner. The executor's packaged 3600 applies only when the run has
   no deadline and neither is set, so a 6-hour governed run's Job lives
   6 hours. This bounds
   the Job near the run's deadline, not at it; the limits are under
   Changes in Detail.
3. The Job's creation request, the wait for its pod to be ready, and
   the pod observation request each get at most the time left when that
   step starts, and at least 1 ms, since a timeout of 0 can read as no
   bound. So a later step gets only what the earlier ones left. Sooner
   settings are kept; the poll interval is unchanged.

Without `:deadline-ms` nothing changes: the task's timeout, else the
operator's, else 3600. N11 §5.3's default for
`:resources/timeout-seconds` now reads "the time left before the run's
deadline, or the executor's configured timeout when sooner; without a
deadline, the executor's configured timeout, else 3600".

## Motivation

N11 §2.2 says capsules must enforce the task timeout. The OCI executor
does since PR #3332: its keep-alive carries the time left. The
Kubernetes executor set `activeDeadlineSeconds` from the executor's
budget (3600 s by default) and waited up to 120 s for the pod,
whatever was left of the run. A run with five minutes left could start
a Job that runs for an hour. A governed run's default limit becomes 6
hours in PR #3328, and a Job cut at 3600 s would end such a run's
capsule after 1 hour.

The run's deadline reaches env-config as `:deadline-ms` from
`runner-preparation/acquire-environment` in PR #3328, the same key
PR #3332 reads.

## Changes in Detail

| File | Change |
|------|--------|
| `kubernetes_run_deadline.clj` (new) | `now-ms`, `ms-left`, `passed-result`, `bounded-resources`, `bounded-config` and `step-config`, the settings for a step that starts now. `bounded-resources` gives the Job the time left, or the soonest timeout someone set, the task's or the operator's, when that is sooner. |
| `kubernetes_settings.clj` | `task-resources` takes the time left and the operator's budget, and passes `bounded-resources` the timeouts the task and the operator set, so the packaged one is not among them. |
| `kubernetes.clj` | `acquire-environment!` refuses past the deadline, builds the Job from `task-resources`' bounded resources, and gives each step `step-config`'s settings when it starts. The executor keeps `:operator-budget`, the `:resources/timeout-seconds` of the operator's config, apart from the packaged defaults it merges in. |
| `interface.clj` | `create-kubernetes-executor`'s docstring says how the lifetime follows the run's deadline. |
| `executor/kubernetes/job-template.yaml` | `activeDeadlineSeconds` is a placeholder for the value above, listed with the others. |
| `specs/normative/N11-task-capsule-isolation.md` | §5.3's default for `:resources/timeout-seconds`. |
| `runtime/messages/en-US.edn` | `:kubernetes/deadline-passed`. |
| `kubernetes_run_deadline_test.clj` (new) | Ten tests. |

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
   2. `bounded-resources`: with no task timeout, 6 h left gives 21600
      s, 90.5 s gives 91 s and 1 ms gives 1 s; a task's 60 s, sooner
      than 90.5 s, is kept; a task's 7200 s, later, gives 91 s; without
      a deadline nothing changes, with or without a task timeout.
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
   6. `acquire-environment!` with 6 h left and no task timeout gives the
      Job 21600 s; with a task's 60 s, 60 s, with or without a
      deadline.
   7. `bounded-config` with the deadline passed gives 1 ms, not 0.
   8. `acquire-environment!` with an operator's executor timeout: 120 s
      under 6 h left gives 120 s; 7200 s over 90.5 s left gives 91 s;
      a task's 60 s under the operator's 120 s gives 60 s.
   9. Without a deadline: a task's 7200 s over the operator's 120 s
      gives 7200 s; the operator's 120 s alone gives 120 s; neither
      gives the packaged 3600.
2. The dag-executor's other Kubernetes test namespaces and
   `executor-test`, unchanged.
3. Mutants: the deadline ignored; the Job's deadline not cut, or
   rounded down; the requests not cut, or only the pod wait cut; every
   step given the first step's bound; no 1 ms floor; and, in source, no
   refusal past the deadline. Each must fail a test above. For the
   lifetime: the packaged 3600 kept under a deadline; a task's timeout
   ignored; `max` for `min`; a task's timeout ignored without a
   deadline; and `task-resources` reading every timeout as the task's,
   or none as the task's.
4. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.

Results: `kubernetes-run-deadline-test`, the six other Kubernetes
namespaces and `executor-test` ran 77 tests and 478 assertions, with 0
failures and 0 errors. The new tests take 2 ms or less each. All seven
var mutants were caught (10, 4, 2, 7, 5, 2 and 1 failed assertions),
and the source mutant failed 3 assertions. The tests over 100 ms, two
`executor-test` registry tests, are on main and unchanged.

After the lifetime change (a Job lives until the run's deadline, or the
task's own timeout when sooner; 3600 only without a deadline):
`kubernetes-run-deadline-test`, the six other Kubernetes namespaces,
`exec-argv-test`, `interface-test` and
`environment-deadline-integration-test` ran 101 tests and 576
assertions, with 0 failures and 0 errors. The six lifetime mutants were
caught: the packaged 3600 kept, 2 failed assertions; a task's timeout
ignored, 2; `max` for `min`, 3; a task's timeout ignored without a
deadline, 2; every timeout read as the task's, 1; none read as the
task's, 1.

The timing pass runs each namespace a second time. In it,
`a-sleep-without-fractions-rounds-up-to-whole-seconds-test` (main's,
unchanged) failed once under load: its command was stopped at the
deadline (exit 124). It passed in the first run.

After the new tests' numbers were named: `kubernetes-run-deadline-test`
ran 8 tests and 32 assertions, with 0 failures and 0 errors, and the
three mutants rerun on it were caught (2, 3 and 2 failed assertions).
The new tests take 42 ms or less. clj-kondo reports nothing on the
changed files, and `bb lint:stratum-files` passes on them.

After the operator's timeout caps the Job too:
`kubernetes-run-deadline-test`, `kubernetes-job-creation-test`,
`kubernetes-readiness-test`, `kubernetes-admission-test`,
`kubernetes-session-mount-test`, `exec-argv-test`, `interface-test` and
`environment-deadline-integration-test` ran 103 tests and 583
assertions, with 0 failures and 0 errors. The six mutants were caught:
the operator's value read from the settings merged with the packaged
defaults, 1 failed assertion; the operator's value ignored, 1; the
task's ignored, 2; `max` for `min`, 6; the caps ignored, 4; the
operator's value ahead of the task's without a deadline, 1. The two new
tests take 6 ms each. clj-kondo reports nothing on the changed files,
and `bb lint:stratum-files` passes on them.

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
