<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): a failed DAG task reports why its sub-workflow failed

## Overview

When a DAG task's sub-workflow failed with no execution error and no
phase `:error :message`, the task reported "Sub-workflow failed". The
runner's own failure event for the same context names the cause: the
gate denial in the response chain, or an anomaly a phase set as its
error. The DAG task now falls back to that message before the generic
one.

## Motivation

In the Linux dogfood loop, run 31 (clj-xref-context-neighborhoods) task
A ended with its review at `:phase/verdict :exhausted`: the review was
rejected on its second and last iteration. The DAG reported the task as
"Sub-workflow failed". The task's checkpoint shows why the message was
empty:

- the guarded `:phase/fail` array's `:verdict/terminal?` branch moved
  the machine to `:failed` and records no `:execution/errors` entry;
- review's `:exhausted` verdict sets no phase `:error`;
- the review's result is a success response (the reviewer ran); the
  phase failed on its gates (`:phase/gate-errors`, `review-approved`
  and `policy-review`).

`extract-sub-workflow-error` reads only execution errors, phase
`[:error :message]` and failed phases' `[:result :error :message]`, so
it found nothing. The runner's failure event
(`runner-failure-event/data`) uses `runner-failure-source/select-failure`,
which also reads a gate denial from the response chain and an
anomaly-shaped phase error. It reports this case as "Gate validation
failed for phase review".

Review stagnation has the same gap: it sets its phase error as an
anomaly (`:anomaly/message`, no `:message`), so a stagnated review in a
DAG task also reported "Sub-workflow failed".

## Changes in Detail

1. `runner-failure-event`: the failure selection in `data` moves into
   the private `selected-failure`. The new public `reason` returns the
   message `data` reports, or nil when no error or cause carries one.
   `data`'s output is unchanged; its default message stays in `data`.
2. `dag-task-execution/extract-sub-workflow-error` uses
   `failure-event/reason` after the failed-result message and before
   the generic "Sub-workflow failed". Earlier sources keep their order,
   so only a task that reported the generic message reports differently.

### Scope

The FSM still records no execution error for a terminal verdict, and
review's `:exhausted` verdict still sets no phase error. The DAG task
reports the same cause the non-DAG failure event already reports.

The returned message is the one `dag-resilience/rate-limit-error?`
scans, as before. The new source adds the run's failure message: the
gate summary, a phase's anomaly message, or a phase's string error. A
rate limit reported as an anomaly is now detected where the generic
message hid it.

## Testing Plan

1. Two cases in `dag-resilience-failover-test`: a review its gates
   denied with no error of its own (built with
   `execution-lifecycle/process-phase-result`, as the runner records
   it) reports the gate denial; a phase whose error is an anomaly
   reports the anomaly's message. Both fail on main with "Sub-workflow
   failed".
2. `runner-failure-event-test`: `reason` is nil when nothing names a
   failure, and equals `data`'s message for a phase anomaly.
3. On the JVM, these namespaces pass: dag-resilience-failover,
   runner-failure-event, workflow-failure-diagnostics, failure-attempt,
   redirect-cap-error, dag-resilience-detection, dag-task-execution,
   dag-orchestrator, dag-operator-control, dag-finalize,
   dag-resilience-execution, runner-dag-context, runner-events,
   runner-event-projection, workflow-failure-publication.
4. clj-kondo reports nothing; stratum-lint passes the four files.

## Deployment Plan

No deployment. The change affects only the message of a failed DAG
task.

## Related Issues/PRs

- Found by the Linux dogfood loop (run 31, clj-xref-context-neighborhoods).
- Follows #2654, which added the failed-result fallback to the same
  function, and #2641, which records the redirect-cap error.

## Checklist

- [x] Regression tests fail on main and pass on this branch
- [x] `runner-failure-event/data` output unchanged (its existing assertions pass unmodified)
- [x] Test fixtures use the producers' shapes: envelope reasons for gate
  errors, the stagnation `sub-anomaly`
- [x] Pre-commit hook passes (no `--no-verify`)
- [ ] CI green
- [ ] Copilot review addressed
