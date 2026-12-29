<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(pipeline-runner): a run's progress is one value

## Layer

Component `pipeline-runner`, internal namespaces: the run loop and its scheduling step. The component's interface does
not change.

## Overview

The run loop kept what a run had done so far in four loop variables: the stage map, the records each stage produced,
the stage runs and the cursors. They are now one map, the run's progress, in a namespace of its own. This is
restructuring: a run does what it did before and returns what it returned before.

## Motivation

First runner PR of #2424. A run that another process can go on with has to write down how each stage ended, and that
process has to rebuild the same progress from what was written. The loop gave it nothing to hold on to:

1. The progress had no name. `step-pipeline` took the four parts among seven arguments and returned them as a vector.
2. Taking a stage's result into the progress was part of running the stage. A process that goes on with a run has
   results and no stage to run, so it needs that step on its own.

The alternative was to leave the loop as it is and have the later PR write the four variables where the loop holds
them. Going on with a run would then rebuild them by a second path, which has to agree with the first on spawned
children, cursors and the order of stage runs. One function that both use cannot disagree with itself.

## Changes in Detail

1. New namespace `pipeline-runner.progress`:
   1. `begin`: the progress of a run that has not started, `:stages` by id, and `:stage-outputs`, `:stage-runs` and
      `:cursors` empty.
   2. `inputs`: what a stage reads. It is the scheduler's `inputs-of` and `collect-inputs`, reading the progress.
   3. `naming-stages`: the context with the names of the run's publish and validate stages, as before.
   4. `start-task!`: marks a stage's task as running.
   5. `advance!`: the progress after a stage ended with a result. It adds the children the stage spawned, ends the
      stage's task, and keeps the stage's run, records and cursor.
   6. `finish` and `give-up!`: what a run leaves when every task is terminal, and when tasks are pending and none is
      ready. Both return the five keys the loop returned before, with `:stages` as a list.
2. `scheduler`: `step-pipeline` becomes `step!`. It takes the run atom, the progress, the connectors and the context,
   and returns the progress after the next ready stage.
3. `run`: `run-pipeline-dag` starts from `progress/begin` and loops on one value. Each of its three branches is one
   call. `skip-remaining-tasks!` moved to `progress` and is private there.
4. Moved code with long inline expressions has named helpers instead, as the Clojure rule asks: `produced-upstream`,
   `into-dataset`, `with-spawned!`, `stage-run` and `ended`.
5. The order of effects on the run atom is the same: mark the task running, run the stage, add its spawned children,
   end the task.
6. The namespace docstrings of `connector-stage` and `spawn` said the scheduler keeps the cursor entries and wires
   spawned children into the DAG. They name the run's progress now.

## Testing Plan

1. The component's 12 test namespaces, unchanged: 144 tests and 771 assertions pass before and after the change.
2. Mutations. The moved code was broken in 32 places, one at a time, and the component's tests were run on each.
   Seven went unnoticed by those tests, in four branches that no test reached. New `progress-test` covers them, and
   all 32 now fail a test:
   1. A stage that ends with records and a cursor: its stage run has neither, both are kept under its id, and its task
      ends. Before, a stage run that kept its records or its cursor passed every test.
   2. A stage that lists one dependency twice and another that produced nothing: it reads the first one's records
      once, and has no dataset for the other. Before, reading a dependency twice passed, and so did an empty dataset
      for a stage without output.
   3. A run whose only stage waits for one it lacks: the loop ends it as failed, with the stage's task skipped and no
      stage run. Validation refuses such a pipeline, so the test builds the run atom itself and calls the loop. Before,
      the loop's branch for a run with nothing ready had no test: it could report success or skip nothing.
3. The three new tests run in the component: none reaches a connector, a file or a process.

## Deployment Plan

None.

## Related Issues/PRs

Part of #2424 (tracker #2421). Based on main; depends on no open PR. The next PR adds the journal that writes each
stage's start and end to the run store, and the replay that rebuilds the progress with `advance!`.

## Checklist

- [x] The run loop returns the same five keys, `:stages` as a list.
- [x] No test of the component changed.
- [x] Every branch of the moved code has a test that fails when it breaks.
