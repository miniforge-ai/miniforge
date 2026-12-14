<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: a run that leaves records out says so

## Layer

1. `pipeline`: the optional `:pipeline/publication` field.
2. `pipeline-runner`: the policy on publish stages and on the run's status.
3. `bases/etl`: when an incremental pipeline's cursor moves. The risk-data pack's policy.

## Overview

A pipeline says whether it may publish while it leaves records out. By default it may not: a rejected record stops
publication before the sink opens. With `:allow-partial` the accepted records are published, and a run that left any
out ends `:partial`, not `:completed`.

## Motivation

Fourth part of #2423. A run that rejected 7 of 100 records and published the rest ended `:completed`, like a run that
published all of them.

## Behavior changes

1. **A pipeline whose quality rules reject a record now fails unless it declares `:allow-partial`.** Before, the
   record was left out without a word and the run completed. `:allow-partial` needs a `:pipeline/record-id`.
2. The risk-data pack declares both, so it publishes what it did before. A run of it that rejects a record ends
   `:partial`.
3. `:partial` is a new run status. The result is still a `schema/success`.
4. An incremental run that ends `:partial` with a failed or unknown delivery keeps the previous cursor.

## Changes in Detail

1. `pipeline`: `validate-pipeline` checks the policy, and refuses `:allow-partial` without a record id.
2. `pipeline-runner`:
   1. `publication`: which rejections a publish stage comes after, the refusal, and the status of a finished run.
   2. `scheduler` gives each stage the rejections of the stages it depends on. A check on another branch does not stop
      a publish stage that never waited for it.
   3. `delivery`: under `:allow-partial` a publish stage completes when some records were delivered. It fails when none
      were, or when the receipts do not account for every record. When rules rejected every record it fails before it
      opens its sink, so an overwriting stage does not empty its target.
   4. `run-statuses` has one definition, in `core`.
3. `etl.cursors`: the rule in point 4 above.
4. `docs/user-guide/pipeline-stages.md`: a section on the two policies.

## Testing Plan

1. `publication-test`, through `execute-pipeline`:
   1. One rejected record under the default policy fails the run, and the sink is never called.
   2. A check on another branch does not count. One behind a pass-through stage does.
   3. Under `:allow-partial`, a rejected, failed or unknown record gives `:partial`, and none gives `:completed`. No
      delivery at all gives `:failed`.
   4. So does a run in which every record was rejected. One whose source had no record completes.
2. `record-id-test`: each policy with and without a record id.
3. `cursors-test`: a partial run moves the cursor only when every record it did not reject was delivered.
4. One control pipeline of the preflight gate and the runner test's ratio pack reject a record on purpose, so both now
   declare `:allow-partial`.

## Deployment Plan

Before updating, add `:pipeline/record-id` and `:pipeline/publication :allow-partial` to any pack that relies on its
rules to filter records.

## Related Issues/PRs

Part of #2423 (tracker #2421), on top of the record outcomes PR. The rejection artifact, the command's output and
recovery follow.

## Checklist

- [x] Under the default policy a run that leaves a record out cannot complete.
- [x] A partial run is told apart from a complete one by its status.
- [x] No cursor moves past a record that was not delivered.
