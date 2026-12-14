<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: stages that share a name no longer lose records

## Layer

`pipeline-runner`: what the scheduler hands to a stage.

## Overview

A stage is given the records of every stage before it, in the order it lists those stages.

## Motivation

The scheduler collected a stage's inputs in a map keyed by stage name and took the records from that map. This had two
faults, and neither gave an error:

1. When two upstream stages shared a name, only one stage's records survived. A spawn function must give its own
   children different names, but two parents may each spawn a child named `Page 1`.
2. With more than eight upstream stages the records came in hash order.

## Behavior changes

1. `:records` holds every upstream record, in dependency order.
2. `:datasets`, which a sink gets as `:publish/datasets`, holds the records of all stages with one name under that
   name. Before, it held those of one of them.

## Changes in Detail

`collect-inputs` takes the records from the stages, not from the map by name.

## Testing Plan

`stage-inputs-test`, through `execute-pipeline`. Both tests fail without the fix:

1. Two stages each spawn a child named `Page 1`. The publish stage after them gives its sink the records of both, and
   the sink's `Page 1` dataset holds both in order.
2. Twelve ingest stages feed one publish stage, whose sink gets their records in order.

## Deployment Plan

No migration.

## Related Issues/PRs

Found while reviewing the work on #2423. #2810 gave each child an id made of its parent's id and its own name, so only
its name can repeat.

## Checklist

- [x] No upstream record is dropped when stages share a name.
- [x] Each upstream stage is read once, even if it is listed twice.
