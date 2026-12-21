<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test: the record outcomes gate

## Layer

Qualification: the scenario `bb qualify pipeline/record-outcomes` runs.

## Overview

The gate for #2423. It runs 100 synthetic records through the entry point of `etl run` into a fake sink service. It
reports one result for each of the issue's six acceptance criteria.

## Motivation

Eighth and last part of #2423. The issue asks for a repeatable command and a report tied to a build and to the hashes of
its fixtures and configuration.

## Changes in Detail

1. `record-outcomes-fixtures`: the records, what the sink answers, and the faults, as data. 7 records have no value, which
   the rule requires. Of the other 93 the sink takes 90, refuses 2, and takes 1 without confirming it.
2. `record-outcomes-service`: the fake service. It keeps the requests it got and how often it took each record. The gate
   adds it, and its own validators, to the registries the runner builds.
3. `record-outcomes-runs`: runs a fixture through `run-pack` and reads back the file the run left.
4. `record-outcomes-criteria`: one judge for each criterion.

| Criterion | Runs it judges |
|-----------|----------------|
| `:outcomes/every-record` | Every run whose validator gave a verdict, failed ones included |
| `:outcomes/by-state` | The partial run: 7 rejected, 90 delivered, 2 failed, 1 unknown, by id |
| `:outcomes/policy` | The partial run, and two under `:require-complete` |
| `:outcomes/verdict-or-error` | A validator that times out, one whose answer cannot be read, one that is not registered |
| `:outcomes/receipts` | Malformed, contradictory, duplicate and missing receipts |
| `:outcomes/recovery` | A recovery, and a second one whose stage says a repeat does no harm |

## Testing Plan

1. `record-outcomes-test` runs the gate through the harness, where every criterion has to pass.
2. It also changes the evidence in 43 ways, such as reporting the unknown record as delivered, or the records of a
   validator that timed out as processed and delivered. Each change has to fail the criterion that judges it.
3. `bb qualify pipeline/record-outcomes` on the committed tree.

The sink is a fake in the same process. The gate does not show how a shipped connector behaves when its service fails.

## Deployment Plan

None.

## Related Issues/PRs

Completes #2423 (tracker #2421), on top of the recover option PR.

## Checklist

- [x] Every criterion of the issue has a judge.
- [x] Every judge fails on wrong evidence.
- [x] No network, credentials or private data.
