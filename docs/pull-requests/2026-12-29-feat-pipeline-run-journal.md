<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(pipeline-runner): a run writes down each stage's start and end

## Layer

Component `pipeline-runner`: a new internal namespace, the scheduling step and the run loop. The context of
`execute-pipeline` takes one more optional key. The component now depends on `pipeline-run-store`, through its
interface.

## Overview

A run can keep a journal. Its caller hands it an owned run of `pipeline-run-store` in the context, under
`:pipeline-run/owned`. The run then records that each stage starts before it starts, and how it ended before anything
goes on from that. A run without the key does what it did before.

## Motivation

Second runner PR of #2424, after #3692. The issue asks that a run "refuse downstream advancement until authoritative
state is durable", and that a process which lost a run cannot commit results to it. The run store holds such a run
and refuses a writer that no longer owns it (#3004, #3005 and #3053). Nothing wrote a pipeline run to it yet.

This PR writes. It does not yet go on with a run whose process died: that needs the stored results taken back into
the run's progress, and is the next PR. Until then a run handed an owned run that already has an ended stage stops
before its first stage. The store refuses to start a stage that is not pending, and the run fails with that anomaly.
No caller passes `:pipeline-run/owned` yet; `etl run` will, in a later PR of #2424.

## Changes in Detail

1. New namespace `pipeline-runner.journal`:
   1. `start!` records that an attempt at a stage starts. It also records whether the stage may run again when nobody
      knows how the attempt ended. Any stage but a publish stage may. A publish stage may when its config has
      `:publish/repeatable? true`, or when a repeat replaces what the attempt wrote: the stage hands its sink a
      `:publish-mode` other than `:append`, which the runner takes to write the sink's whole target. A sink whose
      every publish writes an output of its own is left out: `:pipeline-output` writes under a new run id each
      time it connects, unless its config names one, so a repeat could leave two outputs. A stage on such a sink
      repeats only when its config says so.
   2. `record!` stores the stage's result and ends the attempt. The store refuses a result that does not read back
      from EDN as it was, such as a record that holds an object. The stage then fails as `:not-storable`, without
      its records, and that is what the journal and the run go on with. When the pipeline declares a record id,
      the ids of those records stay on the result, under `:stage/read-ids`, as they do when a spawn fails. The
      run's record outcomes then name each of them as failed. `record!` takes the run's context for that.
   3. `run-identity` gives the id and creation time of the owned run's execution. The pipeline run takes both, so
      every process that goes on with it reports the same run.
2. `scheduler/step!` asks the journal before the stage starts and after it ended. If either write fails, the
   progress gets `:halted`, the anomaly. A stage whose start is not on disk does not start.
3. `run`:
   1. The loop ends on `:halted`, through the new `progress/halt`.
   2. The run fails with the new message `:run/halted`, which names the anomaly's type, and carries the anomaly under
      `:journal/anomaly`. Its caller can then leave the owned run to be resumed.
   3. A halted run ends `:failed` even when its last stage was cancelled.
4. `stage-exec/with-outcome` puts the typed outcome on a stage result. It was private, as `outcome`. The journal
   uses it for a result it had to cut. `execute-stage` counted the rejected records before spawning; it now counts
   them after, which gives the same number, since a failed spawn keeps the stage's rejections.
5. Two messages in the component's catalog.

## Testing Plan

1. `journal-integration-test`, eight tests. They are in `projects/data-foundry/test` because a journalled run waits
   for the disk: they take 51 to 967 ms each on the JVM.
   1. A run with a journal has the outcomes of one without, and the store has every stage completed.
   2. The run has the id and creation time of its execution in the store.
   3. Each attempt says whether it may repeat, for a publish stage that adds, one whose config allows a repeat, and
      one that overwrites.
   4. When another process takes the run before its first stage, during a transform or during a publish, no stage
      starts after that, the run fails with the `:conflict` anomaly, and the deliveries made so far are reported.
   5. A run that is cancelled, and lost before its journal says so, ends failed.
   6. A stage whose record holds an object fails as not storable and keeps the record's id, the next stage is
      skipped, and the journal holds.
   7. A record that cannot be stored still has an outcome. One that an ingest read and one that a transform made
      are each reported as failed.
   8. The fixtures release a run when its pipeline is over, as the caller of `execute-pipeline` has to: its owner
      can write to it no more.
2. `journal-test`, one test in the component, of which stages may repeat: a stage that publishes nothing, a
   publish stage that appends, one with another mode, one on a sink that writes an output of its own, and one
   whose config allows a repeat.
3. `progress-test` gains one test: a run whose progress is halted ends failed, and none of its stages starts.
4. The component's other tests are unchanged. With the new ones, 157 tests and 823 assertions pass on the JVM.
5. I broke the new code in 46 places, one at a time, and ran both sets of tests on each. 45 fail a test. The
   other one, a halted run that goes on, keeps the tests from ending.

Not covered here: going on with a journalled run in another process, and a disk that fails or fills while the
journal writes. The first is the next PR. The store's own tests cover what it returns when a write fails.

## Deployment Plan

None. No caller passes the new key.

## Related Issues/PRs

Part of #2424 (tracker #2421). Builds on #3692 and on the run store: #3004, #3005 and #3053.

## Checklist

- [x] A run without `:pipeline-run/owned` is unchanged.
- [x] No network, credentials or private data.
