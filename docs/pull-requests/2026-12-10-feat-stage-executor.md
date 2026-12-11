<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(pipeline-runner): run one stage on its own with a typed outcome

## Overview

`pipeline-runner/execute-stage` runs one bound stage on its collected
inputs without the scheduler, so a local loop or a durable activity can
call it. Its result says how the stage ended: succeeded, transient failure,
permanent failure or cancelled. It also counts the records a quality rule
rejected and references the records the stage produced. This is the first
part of A4 in #2435.

## Motivation

The stage dispatch lived inside the scheduler's step, and a stage result
had only `:completed` or `:failed`. A caller outside the local loop could
not run one stage, could not tell a failure worth retrying from one that
is not, and could not tell a rule rejecting records from a rule that
broke. #2435 asks for a single-stage executor whose result separates
domain rejection, transient failure, permanent failure, cancellation and
artifact references.

## Changes in Detail

1. `stage-exec/execute-stage stage-def connectors context inputs` takes
   the dispatch the scheduler had and adds `:stage/outcome` to the stage
   result:
   1. `:stage.outcome/kind` is `:succeeded`, `:cancelled`,
      `:transient-failure` or `:permanent-failure`. A failure is transient
      only when its `:anomaly/category` is one `response/retryable?`
      accepts (unavailable, busy, interrupted, timeout). Every other
      failure, including configuration errors, a missing connector and a
      rule that throws, is permanent, so nothing with effects is retried
      on a guess.
   2. `:stage.outcome/rejected` counts records an error-severity quality
      rule filtered out. It is the report's total minus the records kept:
      `:report/failed` also counts warning violations, whose records stay.
   3. `:stage.outcome/artifacts` references the records the stage produced
      by stage id and count. A stage that produced none, such as a
      publish, has none.
2. Cancellation: when the context's `:cancelled?` fn returns true, the
   stage does not start and no connector opens; its status is
   `:cancelled`. A stage whose `:stage/family` is missing or not one of
   `pipeline/stage-families` fails as a configuration error before
   dispatch, so no transform or pass-through runs for it.
3. The scheduler calls `execute-stage`. A cancelled stage fails its task
   and skips the rest, as a failure does; before, any status other than
   `:failed` marked the task complete. The run then ends `:cancelled`
   (already one of `run-statuses`) with a "cancelled" message.
4. `exception-context` keeps an ex-info's `:anomaly/category`, so a
   connector that throws an ex-info carrying a retryable category
   classifies as transient.
5. A transform's records, and an ingest's extracted records, are realized
   inside their executor's catch (an ingest's before its connection
   closes). A lazy result whose records throw when read fails its own stage;
   before, the throw escaped `execute-stage` when the outcome counted the
   records, and in a run it surfaced in whatever stage read them next.
6. The interface exports `execute-stage`.
   `pipeline-runner` declares its existing use of `response` in its
   `deps.edn`.

Not in this PR: binding an admitted plan (#2744) to rule fns and
connectors for this executor (the second part of A4), spawn decisions as
data (A5), and the backend protocol with submit, status, await and cancel
(A6). Content hashes of artifacts come with the parity gate (A7).

## Testing Plan

1. `stage-exec-test`, through the interface:
   1. Connector failures: an unavailable answer and a thrown timeout
      anomaly are transient; an incorrect answer, a plain exception and a
      missing connector are permanent.
   2. A cancelled stage has status and kind `:cancelled` and makes no
      connector call; a stage whose `:cancelled?` returns false runs.
   3. A completed ingest references its records by stage id and count; a
      publish references none.
   4. An error rule rejecting one of three records: succeeded, one
      rejection, two records referenced. A warning rule: no rejection,
      three records. A throwing rule: permanent failure.
   5. Through `execute-pipeline`: each stage run carries its outcome; a
      cancelled run ends `:cancelled` with the later stage skipped; a
      cancel during the first stage lets it finish, cancels the second,
      and the run's message names the cancelled stage.
   6. A transform or an extract whose lazy records throw fails its stage
      as permanent.
      A missing or unknown family is a permanent failure, and neither its
      registered transform nor pass-through runs.
2. The existing `pipeline-runner`, `workbench-etl-adapter` and ETL base
   tests pass.
3. Mutation checks: no retry classification, an exception losing its
   category, counting rejections from `:report/failed`, no cancel check,
   the old scheduler rule that completes a cancelled task, wrong artifact
   references, leaving transform or extracted records unrealized, and
   dropping the family check each fail a test.

## Deployment Plan

None. Existing runs behave as before unless a caller passes `:cancelled?`;
stage runs gain the `:stage/outcome` key.

## Related Issues/PRs

Part of #2435 (tracker #2421). Follows the #2422 preflight work and the A3
admission PR #2744.

## Checklist

- [x] One stage runs without the scheduler.
- [x] The outcome separates rejection, transient and permanent failure,
      cancellation and artifact references.
- [x] A cancelled stage opens no connector and ends the run `:cancelled`.
