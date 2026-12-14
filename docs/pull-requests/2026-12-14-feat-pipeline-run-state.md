<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: the state a pipeline run leaves behind, and the changes to it

## Layer

A new component, `pipeline-run-store`. This PR has its pure part: one schema and the functions that change a run's
state. Nothing uses it yet.

## Overview

A run's state holds its admitted plan, the process that owns it, and each stage's status and attempts. Five functions
change it: a run begins, a stage's attempt starts and ends, a new owner takes over, and the run ends. Each returns the
next state or a `:conflict` anomaly.

## Motivation

First part of #2424. A pipeline run lives in memory only, so a run whose process dies cannot go on. The later parts
store this state, hold one owner per run, and resume from it.

## Changes in Detail

1. `stage-schema` and `schema`: Malli schemas for an attempt, a stage and a run. All are closed maps. The plan's schema
   is `pipeline-plan`'s.
2. `transition`:
   1. `start-attempt` records an attempt before the stage starts. It says whether the stage may run again when nobody
      knows how the attempt ended. Refused unless every stage it depends on has completed.
   2. `end-attempt` takes the attempt's number, its owner's epoch and the run's execution id. It refuses any attempt but
      the running one. The children of a stage that succeeded join the run, as `pipeline-runner` wires them.
   3. `take-over` gives the run its next owner and epoch. A stage with a running attempt goes back to pending when the
      attempt is repeatable. Otherwise it becomes `:unknown`.
   4. Once some stage has failed, was cancelled or is unknown, both skip every pending stage. That includes a stage
      which would run again, and children of a stage that was still running.
   5. `end-run` is refused while a stage is pending or running. It ends a run as completed or partial only when every
      stage completed.
3. `data-foundry` lists the component, and `workspace.edn` marks it as necessary until `pipeline-runner` uses it.

## Design Notes

1. The state has no records. A later part keeps each stage's result in a file of its own.
2. `:unknown` is a stage status of its own. A publish attempt cut short may have sent its records, so the run must not
   call it failed or send them again.
3. The functions do not check their arguments against the schema. The store will check each state before it writes it.

## Testing Plan

`transition-test` takes a three-stage plan through each change. It covers children, a stage that does not complete, a
new owner, a stale attempt and every refusal. Two stages that run at once show that nothing starts after one of them
fails. The states it builds match the schema.

## Deployment Plan

None.

## Related Issues/PRs

Part of #2424 (tracker #2421). It uses the admitted plan from #2744.

## Checklist

- [x] An earlier owner's attempt, or one of another execution, cannot end a stage or add children.
- [x] An interrupted attempt that must not be repeated ends as unknown.
- [x] A stage that does not complete ends every stage that waits for it.
- [x] A run with such a stage cannot end as completed.
