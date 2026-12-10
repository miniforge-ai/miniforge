<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): the multi-parent log names the fan-in tasks

## Overview

`:dag/multi-parent-detected` is the log that shows a fan-in plan's
shape. Its `:multi-parent-tasks` field was always nil, so the log said a
plan had multi-parent tasks without saying which. It now lists them.

## Motivation

In the Linux dogfood loop, run 27 (rn-11-tool-operational-semantics)
planned task C on both task A and task B. The run logged
`:dag/multi-parent-detected` with `:multi-parent-tasks nil`.

`log-multi-parent-detected!` read `:multi-parent-tasks` from the top of
the map `dag/validate-dag-forest` returns. That map is an
`:anomalies/dag-non-forest` anomaly built with `anomaly/sub-anomaly`,
which puts the task list under `:anomaly/data`.
`dag_non_forest_anomaly_shape_test` asserts the key is not at the top
level. The existing orchestrator test checked only that the event was
logged, not what it carried.

## Changes in Detail

1. `dag-plan/log-multi-parent-detected!` reads the task list from
   `[:anomaly/data :multi-parent-tasks]` and binds it before building
   the log data.
2. `execute-plan-as-dag-accepts-diamond-test-v2` asserts that the logged
   `:multi-parent-tasks` names task D, the diamond's fan-in task.

### Scope

The anomaly interface exports no accessor for an anomaly's data, so the
fix reads `:anomaly/data`, a field of the `Anomaly` schema, as other
workflow code does (`runner-failure-event`, `checkpoint-directory`).
Nothing else reads this log's field; the plan still runs as before.

## Testing Plan

1. `dag-orchestrator-test`, `dag-task-execution-test` and
   `dag-finalize-test` pass on the JVM (36 tests, 110 assertions).
2. With the previous `dag_plan.clj`, the new assertion fails:
   expected `[id-d]`, actual `[]`.
3. clj-kondo reports nothing; `stratum-lint --fix` leaves the changed
   files unchanged.

## Deployment Plan

No migration. The log gains the task list.

## Related Issues/PRs

Found by the Linux dogfood loop (run 27, rn-11-tool-operational-semantics).

## Checklist

- [x] Regression test fails on the previous code
- [x] Adversarial review and pinned-standards check
