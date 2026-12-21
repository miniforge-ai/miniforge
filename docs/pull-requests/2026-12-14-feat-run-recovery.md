<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: a run can go on from one that left deliveries open

## Layer

1. `connector`: a protocol for a sink that writes a whole output each time.
2. `pipeline-runner`: recovery rules, and the publish stage that follows them.

## Overview

`execute-pipeline` takes an earlier run of the same pipeline under `:pipeline-run/recovers`. It runs the pipeline
again from its sources, but a publish stage does not send a record the earlier run delivered. The finished run
accounts for the records of both.

## Motivation

Sixth part of #2423, which asks for a recovery that retries only unresolved deliveries, and leaves confirmed ones and
the final totals as they were. Until now the only way to deliver two failed records was to run everything again, and
send the other ninety a second time.

## Changes in Detail

1. `recovery`, a new namespace:
   1. `due` splits a stage's records into those to send and the earlier deliveries that stand. A record is kept when
      it was delivered. It is also kept when its delivery is unknown, unless the stage's config has
      `:publish/repeatable? true`.
   2. A stage that writes its whole target each time ignores the earlier run. Given only the open records, it would
      lose the others. Either its `:publish-mode` is `:overwrite`, or its sink has the new protocol `WholeOutputSink`.
      The pipeline-output connector has it, because it writes a complete output whatever the mode.
   3. `outcomes-after` joins the outcomes of both runs. An earlier delivery stands wherever this run made none, and a
      record the source no longer returns keeps its earlier outcome, rejected ones included. A stage that writes its
      whole target replaces its earlier deliveries only when it called its sink. A record read again keeps its
      earlier rejection when this run gave it no verdict, as when its check failed.
   4. `rejections-not-lifted`: a record that a rule rejected then, and that this run has not read, is still rejected
      at the publish stages after that rule. Under `:require-complete` they publish nothing until the source returns
      it corrected. A rejected outcome names the stages of its rules under `:rule/stages`, by name, as a stage's id
      may change from run to run. A rejection by a stage that this run does not have, such as a spawned stage that
      was not spawned again, holds back every publish stage.
   5. A rejected record keeps its outcome when an overwriting stage writes its target again without it.
   6. `problem` refuses a run of another pipeline or version, one without outcomes, and a pipeline without a record
      id. It also refuses outcomes that are damaged, as a file's may be. Otherwise a lost delivery state would send
      the record again.
2. `connector-stage` sends the sink only the due records, in `:publish/datasets` too. A stage with nothing due does
   not open its connector.
3. `delivery` counts the kept deliveries as the stage's own. Under `:require-complete` a recovery therefore completes
   only when every delivery of both runs succeeded.
4. `run` puts the earlier run's id in the new run, under `:pipeline-run/recovers`. It fails a run whose outcomes show
   too few deliveries at some publish stage. That happens when a spawn function asked for the stage in the earlier run
   only. Under `:require-complete` it also fails a run that keeps a record no stage finished with, one the source no
   longer returns. Under `:allow-partial` that record makes the run `:partial`.

A run without an earlier one behaves as before.

## Testing Plan

1. `recovery-test`, through `execute-pipeline`, checks what the sink was given in each case:
   1. Of four records, delivered, rejected, failed and unknown, only the failed one is sent.
   2. The unknown one is sent too when the stage says a repeat does no harm.
   3. A recovery that fails can be recovered, and the confirmed record is never sent again.
   4. With nothing due, a sink that cannot be reached is not asked.
   5. A record the source no longer returns stays open, and fails a `:require-complete` run.
   6. A stage that overwrites gets every accepted record, and so does a sink that writes a whole output each time.
   7. A rejected record the source no longer returns is still counted. Under `:require-complete` it stops publication.
   8. A stage that overwrites, but fails before it calls its sink, leaves the earlier deliveries as they were.
   9. A recovery that reads only rejected records fails, unless the earlier run had published some.
   10. A publish stage that is not spawned again leaves its failed record open, so the run fails and names the stage.
   11. A record read again whose check fails keeps its rejection, so a third run without it publishes nothing. A
       rejection by a stage that the run does not have also holds.
   12. A rejection on a branch of its own does not hold back the publish stage of another branch.
   13. A record whose transform failed, and that the source no longer returns, keeps the recovery from completing.
2. The pipeline-output connector's tests check that it says so.
3. The runner's other tests pass unchanged, apart from the shared fixture and a rejected outcome that now names its
   stage.

## Deployment Plan

None. Nothing sets `:pipeline-run/recovers` until the command does.

## Related Issues/PRs

Part of #2423 (tracker #2421), on top of the outcome files PR. The command's `--recover` option follows.

## Checklist

- [x] A confirmed delivery is not sent again.
- [x] An unknown delivery is not sent again unless the stage allows it.
- [x] Every record of both runs is accounted for.
