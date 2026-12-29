<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test: the record outcomes gate's fixtures and run harness

## Layer

Qualification, test code only: what the scenario behind `bb qualify pipeline/record-outcomes` runs its records through.

## Overview

The fixtures, the fake sink service and the run harness of the gate for #2423. The harness runs 100 synthetic records
through the entry point of `etl run` into a fake service and returns what each run did as plain data. This PR has no
criteria and no gate.

## Motivation

The gate was one PR of 619 reportable lines, over the limit of 600. It is now three PRs, one for each layer: this
harness, the criteria that judge its runs, and the gate that reports them.

## Changes in Detail

1. `record-outcomes-fixtures`: the records, what the sink answers, and the faults, as data. 7 records have no `:value`,
   which the rule requires. Of the other 93 the sink takes 90, refuses 2, and takes 1 without confirming it.
2. `record-outcomes-service`: the fake service. It keeps the requests it got and how often it took each record.
   `with-service` adds its sink, and the gate's validators, to the registries the runner builds.
3. `record-outcomes-pipelines`: the pipeline and the environment each fixture declares.
4. `record-outcomes-runs`: `run-in-order` runs fixtures one after the other against one service. A fixture that recovers
   goes on from the run before it. Each run comes back as a map of what the caller was told, the file the run left, and
   what the service got.
5. `record-outcomes-observe`: `observe` runs the three delivery fixtures against one service and every fault against a
   service of its own.

The sink refuses a request whose `:publish/record-ids` are not the ids of the records beside them, in order. A runner
that stopped passing the ids, or passed stale ones during a recovery, would fail the run. A review of the single PR
found that the fake ignored the option.

## Testing Plan

1. `record-outcomes-service-test`: the service takes the records it is given and answers with a receipt for each. It
   refuses a request with no ids, an id too few, the id of another record, or the ids in another order, and takes
   nothing.
2. `record-outcomes-runs-integration-test`: every fixture has a run under its id. The run that leaves records out says
   what the service got. A recovery names the run before it and sends only its own records. The recoveries share a
   service, and a fault has its own. Each broken sink and each broken validator shows in its run as the problem or the
   error its fixture expects.

The second test runs every fixture through the entry point. Together the runs took 708 ms when measured, over the
100 ms limit for a test in a component or base, so the test is in `projects/data-foundry/test`.

The sink is a fake in the same process. The harness does not show how a shipped connector behaves when its service
fails.

## Deployment Plan

None.

## Related Issues/PRs

Part of #2423 (tracker #2421). First of the three PRs that replace the single gate PR; the criteria PR builds on it.

## Checklist

- [x] No production code changes.
- [x] No network, credentials or private data.
- [x] The test that runs the fixtures is a project test.
