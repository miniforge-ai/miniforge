<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test: a recovery whose overwriting stage confirms nothing fails and names the stage

## Layer

`pipeline-runner`: one test of the run, and one docstring.

## Overview

A test for a case that review of #3023 found, and a docstring that described it wrongly.

## Motivation

Part of #2423. A publish stage that writes its whole target can be given no records in a recovery. If its sink
then answers without a list of receipts, the stage completes, but nothing confirms what the target holds. The rules
of #3636 make the earlier run's deliveries at that stage `:unknown`, and the run of #3023 fails and names the stage.

The failure message had called such a stage one the run does not have, and #3023 reworded it. That PR was at its
size limit, so two things were left for this one:

1. No test ran the case through `execute-pipeline`. The rules had a test of their own.
2. The docstring of `publication/left-open` said that a stage of this run that did not do what the policy asks has
   failed the run. This stage did not, and it completed. Nor did a stage that never started because another one
   stopped the run.

## Changes in Detail

1. `recovery-test`: `test-an-overwrite-that-nothing-confirms-fails-the-run`, with a sink that answers `nil`.
2. `publication/left-open`: the docstring says that in a run that recovers none, such a stage failed or the run
   stopped before it started. It names the two kinds of stage that leave earlier deliveries open and fail nothing. One
   was not spawned again. The other wrote over its target when its sink confirmed nothing.

No behavior changes.

## Testing Plan

1. The new test: the stage completes, the earlier delivery is `:unknown`, and the run fails with the message for
   open deliveries, naming the stage.
2. The test fails when the rules keep the earlier delivery as delivered, and when the run does not ask about open
   deliveries.

## Deployment Plan

None.

## Related Issues/PRs

Part of #2423 (tracker #2421). Follows #3023 and #3636.

## Checklist

- [x] The case runs through `execute-pipeline`.
- [x] The docstring says what the code does.
