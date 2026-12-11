<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(pipeline-runner): a failed assert in a transform fails its stage

## Overview

A transform fn whose `assert` fails now fails its stage with a permanent
outcome, as a transform that throws an exception does. Before, the
`AssertionError` escaped `execute-stage` and `execute-pipeline`.

## Motivation

`apply-transform` caught `Exception`. A failed `assert`, or a failed
`:pre` or `:post` condition, throws `AssertionError`, which is an `Error`,
not an `Exception`. Quality rules (data-quality's `invoke`) already catch
it beside `Exception`, and the spawn fn catch in PR #2810 does the same
after review there. Transform fns come from the same place, the run's
context, so the stage boundary should treat them alike.

## Changes in Detail

1. `processing-stage/apply-transform` catches `AssertionError` beside
   `Exception`, inside the same `doall`, so an assert that fails while the
   lazy records are read is caught too. Other JVM errors stay fatal.

## Testing Plan

1. `stage-exec-test/test-a-transform-whose-assert-fails-fails-its-stage`:
   a transform whose assert fails directly, and one whose lazy records
   fail an assert when read, each give a failed stage with a permanent
   outcome and `:error-type` `java.lang.AssertionError`.
2. Without the new catch, the test errors.
3. The pipeline-runner stage, interface and preflight tests pass: 67
   tests, 267 assertions.

## Deployment Plan

None. A pipeline whose transform fails an assert now gets a failed run
result instead of an exception.

## Related Issues/PRs

1. #2810: spawn decisions, whose review found this gap for spawn fns.
2. #2452: a quality rule that fails to run is an execution error.
