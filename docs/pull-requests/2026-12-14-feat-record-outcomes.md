<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: a run lists what became of every record

## Layer

1. `pipeline-runner`: the finished run's data.
2. `pipeline`: one check on the definition.

## Overview

The run of a pipeline that declares `:pipeline/record-id` lists one outcome per record. Each says how far processing
got, what the quality rules said, and what each publish stage did with the record.

## Motivation

Third part of #2423. A run reported counts by stage. A record that a rule rejected or a transform dropped was gone
from the result.

## Behavior changes

A pipeline that declares a record id gains `:pipeline-run/record-outcomes`. Its publish stages need different names.
Other pipelines run as before.

## Changes in Detail

1. `record-outcomes`: a pure function over what a finished run holds. The inputs are its stages, the ids each one
   produced and the stage runs.
2. `run` adds the outcomes to the run, whether it completed, failed or was cancelled.
3. Deliveries are listed by stage name, so a name stands for one publish stage. `validate-pipeline` refuses a pipeline
   with a record id in which two share a name. A stage that spawns a publish stage with a taken name fails.
4. A stage whose spawn function fails keeps the ids of the records it read, under `:stage/read-ids`. Its records are
   gone from the result, and the outcomes would have missed them.
   A stage that produced a record without an id keeps the ids of the others there.
5. `docs/user-guide/pipeline-stages.md` describes all this.

## Testing Plan

`record-outcomes-test`, through `execute-pipeline`:

1. One record rejected and three answered differently by the sink give four outcomes, in order.
2. A failed transform, a sink that cannot be reached and a publish stage that never started are told apart.
3. Records an aggregate adds up are consumed, unless they were also published themselves.
4. A pipeline with no declaration reports no outcomes.
5. A spawned publish stage with a taken name fails the stage that spawns it. `record-id-test` covers the definition.
6. An ingest stage that waits for another neither consumes nor fails that one's records.
7. Records read before a spawn function failed are listed as failed.
8. So is a record read beside one without an id.
9. Records a validate stage never took up, because the run was cancelled or another stage failed first, are pending.

## Deployment Plan

No migration.

## Related Issues/PRs

Part of #2423 (tracker #2421), on top of the record id PR. The publication policy, the rejection artifact and recovery
follow.

## Checklist

- [x] Processing, verdict and delivery are separate answers.
- [x] No record a stage produced is missing from the outcomes, and none is listed twice.
- [x] A delivery that was never attempted is not reported as unknown.
