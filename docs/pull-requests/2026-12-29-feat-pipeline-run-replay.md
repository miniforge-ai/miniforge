<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(pipeline-runner): a run goes on after its process died

## Layer

Component `pipeline-runner`: a new internal namespace, one new function in `connector-stage`, and the run's start.
No interface function changes. Test support: `etl.qualification.jvm` in `bases/etl/test`, and `journal-worker` in the
project's tests.

## Overview

A run whose context holds an owned run with ended stages goes on after them. It takes the results that the journal
stored for those stages into its progress and runs none of them again. Without this, such a run stopped before its
first stage.

## Motivation

Third runner PR of #2424, after the journal PR, #3694. The issue asks that a run "safely resume after process death
using the same durable local state". The journal writes that state; this PR reads it back.

No caller passes `:pipeline-run/owned` yet; `etl run` will, in a later PR of #2424.

## Changes in Detail

1. New namespace `pipeline-runner.replay`. `replay!` asks the run store for what each ended stage left, in the order
   the stages ended. Each result goes through `progress/start-task!` and `progress/advance!`, the steps that a
   running stage's result goes through. So the run atom, the spawned stages, the stage runs and the records that
   later stages read are as they were.
2. `run` calls `replay!` before its loop. A fresh owned run has no ended stage, and a run without a journal has no
   owned run: both start from an empty progress, as before.
3. A stage that the store ended as `:unknown` has no result. The store does that to a stage whose attempt was
   running when its process died, and was recorded as one that may not repeat. That is a publish stage that adds
   to its target, or whose sink writes an output of its own on each publish, unless its config says that a repeat
   does no harm. `connector-stage/interrupted-publish` gives its result:
   1. The stage fails, with the error kind `:interrupted` and the new message `:run/publish-interrupted`.
   2. Each record that was due has the delivery `:unknown`, since the sink may have written any of them.
   3. What a run that this one recovers delivered stands, as in `execute-publish-stage`.
   4. The sink is not opened.
4. A stage that was running and may repeat is pending again in the store, so the run starts it again.
5. If a stored result cannot be read, the progress gets `:halted` with the store's anomaly. No stage runs, and the
   run fails with that anomaly under `:journal/anomaly`.
6. `delivery/unaccounted` is public within the component, for `interrupted-publish`.

Two things to know:

1. A replayed stage's cursor entry has the time of the replay under `:cursor/updated-at`, because
   `progress/advance!` stamps the entry when it takes the result.
2. The store does not say how far an interrupted stage got. A publish stage that died after its start was written
   down but before it opened its sink, or one that would have refused to publish, is reported the same way: failed,
   with each record that was due unknown.

## Testing Plan

1. `journal-integration-test` gains six tests, in `projects/data-foundry/test` with the others. The first five take
   90 to 549 ms each on the JVM; the sixth starts a JVM and took 37 to 41 s here.
   1. A process dies during the extract or the transform. The next one runs that stage again and none before it,
      every stage ends completed, and the outcomes are those of a run without a journal.
   2. A process dies while it publishes. The next one does not call the sink; the stage fails as interrupted, each
      delivery is unknown, and the store has the stage as `:unknown`.
   3. The same, at a stage that says a repeat does no harm, or that hands its sink a publish mode other than
      `:append`: the next one publishes again, and the run completes.
   4. A run whose stages all ended, completed or failed, is resumed: no stage runs, and the outcomes and the run id
      are the same.
   5. The store cannot read a result: no stage runs, and the run fails with the store's anomaly. The test puts the
      anomaly in the place of `ended-results`, at the store's interface.
   6. A JVM of its own begins the run and halts while it publishes (`Runtime.halt`): no handler runs and nothing
      is closed, as when the process is killed. The test's process then goes on with the run. It runs no stage
      again and calls no sink, each delivery is unknown, and the store has the four earlier stages completed and
      the publish `:unknown`. In tests 1 to 3 the process dies by an `Error` thrown in the test's own JVM, which
      unwinds and releases the run; this test shows that the result does not need the unwinding.
      `journal-worker` is that JVM's `-main`. `etl.qualification.jvm` starts it with this JVM's classpath; the
      durable-runs gate, later in #2424, will use it for its processes too. One case only, because the worker
      loads the runner from source.
2. New `connector-stage-test` in the component, two tests of `interrupted-publish`: its status, error kind and
   message, and which deliveries are unknown with no earlier run, with one that delivered a record, and at a stage
   that writes its whole target.
3. The component's tests and the integration tests pass on the JVM: 165 tests, 869 assertions. The two component
   tests took 0 ms each. The worker's closing comment block was evaluated there, and the helper's under babashka.
4. I broke the new code in 19 places, one at a time, and ran both sets of tests on each. Two went unnoticed at
   first. The status written in `interrupted-publish` had no effect, because the outcome carries its own; the
   function takes the status from the outcome now. And the component test read the deliveries into a map, which
   hid a record listed twice; it compares the list now. All 19 fail a test.

Not covered here: `etl run` handing a run to the runner, and resuming it from the command line. Both are later PRs
of #2424.

## Deployment Plan

None. No caller passes `:pipeline-run/owned`.

## Related Issues/PRs

Part of #2424 (tracker #2421). Base: `main`; it depends on no open PR. It builds on #3694 and #3692, both merged.

## Checklist

- [x] A run without `:pipeline-run/owned`, and a fresh owned run, are unchanged.
- [x] No network, credentials or private data.
