<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(verify): a DAG run's tasks run one test command at a time by default

## Overview

When a spec run splits into DAG tasks, the tasks run in parallel and each
task's verify phase runs the repo's test command on its own. Nothing bounded
how many of those ran at once. Now the DAG loop makes one set of test-run
slots per run, every task's sub-workflow gets that set, and verify holds a
slot while its test command runs. The number of slots comes from the new
config key `[:workflow :max-concurrent-test-runs]`, default 1.

## Motivation

In this repo the test command is `bb test`, a Polylith test JVM of several
GB. The Linux dogfood loop's container has a 16 GB memory limit, so two or
three overlapping verify runs exceed it and the kernel's out-of-memory killer
stops one of them.

In the `n08-otel-trace-context` run on main at 4fba71ba8 (9 tasks, 3 roots
running in parallel), `dmesg` recorded seven such kills in 46 minutes, each a
test JVM with 4.6–6.2 GiB of anonymous memory, for example:

```text
Memory cgroup out of memory: Killed process 16117 (java) total-vm:9528604kB, anon-rss:6504276kB
```

The last four came while nothing outside the run was using memory. A kill
fails the task's `:tests-pass` gate with exit code 137
(miniforge-ai/miniforge#2628 reports it as a likely kill, not a failing test),
costs a 13–15 minute verify round, and sends the task back to implement,
where nothing can fix it. All twelve of the run's verify rounds failed, eight
of them on `:tests-pass`, and the run was cancelled. An earlier run of
`dogfood-handoff-redirect-loop` lost three verify rounds the same way with
two tasks.

## Changes in Detail

1. `phase-software-factory/verify.clj`: `with-test-run-slot` calls a test
   run holding one permit of the slots it is given and releases the permit
   when the run returns or throws. Without slots (a run with no DAG) the
   test run is called directly. `enter-verify` wraps both test paths, host
   and capsule, reading the slots from `[:execution/opts
   :dag/test-run-slots]`. A wait interrupted before a permit is free runs no
   tests, restores the interrupt flag and returns an `:interrupted?` failure
   with the new message `:verify/interrupted-waiting`, as `run-tests!` does
   for its own interrupt. Once verify holds a slot it checks the run's
   control state and, if the run was cancelled while it waited, runs no
   tests and fails with the new message `:verify/run-stopped`. Without that
   check, a cancel would leave every queued task to run its full test
   command in turn.
2. `phase-software-factory/run_control.clj` (new): `run-stopped?` moves
   here unchanged from a private function in `implement.clj`, so implement
   and verify read the stop the same way.
3. `workflow/dag_loop.clj`: `execute-dag-loop` makes the run's slots, a fair
   `java.util.concurrent.Semaphore`, and puts them on the context as
   `:dag/test-run-slots`, next to `:dag/branch-registry`. `test-run-slots`
   reads the permit count from the merged config. A value that is not an
   integer from 1 to `Integer/MAX_VALUE` is logged as
   `:dag/test-run-limit-invalid` and replaced by 1: 0 would hold every
   verify forever, and a larger count is not a valid `Semaphore` permit
   count, so the run would fail before its first task. The stratum autofix
   moved `execute-dag-loop` from Layer 1 to Layer 2, since it now calls a
   Layer 1 function.
4. `workflow/dag_sub_workflow.clj`: `task-sub-opts` carries
   `:dag/test-run-slots` into each task's sub-workflow opts, as it carries
   `:control-state`.
5. Config: `:workflow {:max-concurrent-test-runs 1}` in
   `resources/config/default-user-config.edn` and its fallback copy, the key
   in the CLI's `config-schema.edn` (so `mf config set` and
   `mf config validate` accept it), and a "Concurrent test runs" section in
   `docs/configuration.md`.

## Design

A semaphore made per run and handed down the same path as the run's
control state keeps the limit's state in one place, created and dropped
with the run. The easier options were rejected: a process-wide semaphore
would be global state shared by unrelated runs, and lowering
`:max-parallel` would also serialize implement and review, which use
little memory.

## Scope

- The limit is per run, not per host. Two `mf run` processes on one host
  each get their own slots.
- Only verify's test command holds a slot. Any other test JVM a task
  starts, such as a pre-commit hook run by a commit in the task's worktree,
  is not counted.
- `:max-parallel` (how many tasks a batch launches, default 4) is unchanged:
  tasks still implement and review in parallel and wait only for a test
  slot.

## Testing Plan

1. New `verify-test-run-slot-test`:
   - without slots the test run is called directly;
   - with one slot and two tasks whose verify overlaps, the second task's
     tests start only after the first task's tests return, and the slot is
     free afterwards;
   - a test run that throws frees the slot;
   - an interrupt while waiting runs no tests, returns an interrupted
     failure, keeps the interrupt flag set and adds no permit;
   - `enter-verify` holds a slot while `run-tests!` runs and frees it after;
   - a verify waiting for the slot when the run is cancelled runs no tests
     once the slot frees, reports `:verify/run-stopped` and frees the slot.
2. New `dag-test-run-slots-test`: a three-task fan-out plan run through
   `execute-plan-as-dag` gives every task's sub-workflow the identical
   semaphore with the configured number of permits (2 and
   `Integer/MAX_VALUE`), and for 0, -1, `Integer/MAX_VALUE` + 1, nil, `"2"`
   and 1.5 gives one permit and logs the warning.
3. `user-defaults-test`: the shipped defaults and the fallback resource both
   set the limit to 1.
4. The new tests and the existing verify, implement, DAG orchestrator,
   operator-control, cancel and CLI config tests: 207 tests, 804
   assertions, no failures.
5. `mf config set workflow.max-concurrent-test-runs 2` writes
   `:workflow {:max-concurrent-test-runs 2}`, and a non-integer value is
   refused.
6. `stratum-lint --fix` leaves every changed Clojure file unchanged and the
   plain pass reports nothing; clj-kondo reports no errors or warnings.

## Deployment Plan

Behavior change: a run whose DAG tasks reach verify at the same time now
runs their test commands one after another, so it takes longer than before
whenever those tasks' verify phases overlap. On a host with the memory for
more, raise the limit:

```bash
mf config set workflow.max-concurrent-test-runs 2
```

## Related Issues/PRs

- Found by the Linux dogfood loop (`n08-otel-trace-context` and
  `dogfood-handoff-redirect-loop` runs).
- miniforge-ai/miniforge#2628 made these kills read as a likely kill rather
  than a failing test.

## Checklist

- [x] Tests pin the limit across overlapping verify runs
- [x] Config key documented and accepted by `mf config set`
- [x] Adversarial review and pinned-standards check
