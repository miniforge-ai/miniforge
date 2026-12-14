<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: a run lists what became of every record

## Layer

`pipeline-runner`: the finished run's data.

## Overview

The run of a pipeline that declares `:pipeline/record-id` lists one outcome per record. Each says how far processing
got, what the quality rules said, and what each publish stage did with the record.

## Motivation

Third part of #2423. A run reported counts by stage. A record that a rule rejected or a transform dropped was gone
from the result.

## Behavior changes

Such a run gains `:pipeline-run/record-outcomes`. Nothing else changes.

## Changes in Detail

1. `record-outcomes`: a pure function over what a finished run holds. The inputs are its stages, the ids each one
   produced and the stage runs.
2. `run` adds the outcomes to the run, whether it completed, failed or was cancelled.
3. `docs/user-guide/pipeline-stages.md` describes them.

## Testing Plan

`record-outcomes-test`, through `execute-pipeline`:

1. One record rejected and three answered differently by the sink give four outcomes, in order.
2. A failed transform, a sink that cannot be reached and a publish stage that never started are told apart.
3. Records an aggregate adds up are consumed, unless they were also published themselves.
4. A pipeline with no declaration reports no outcomes.
5. Two publish stages that share a name report the worse of their two deliveries.

## Deployment Plan

No migration.

## Related Issues/PRs

Part of #2423 (tracker #2421), on top of the record id PR. The publication policy, the rejection artifact and recovery
follow.

## Checklist

- [x] Processing, verdict and delivery are separate answers.
- [x] No record a stage produced is missing from the outcomes, and none is listed twice.
- [x] A delivery that was never attempted is not reported as unknown.
