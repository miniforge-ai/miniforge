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

Last part of #2423. The issue asks for a repeatable command and a report tied to a build and to the hashes of its
fixtures and configuration.

This PR was 619 reportable lines, over the limit of 600. Its fixtures and run harness are now #3683, and its
criteria are #3684. Both merged before it. What is left here is the gate.

## Changes in Detail

1. `record-outcomes`: the gate, with its six criteria, and the scenario. The scenario gathers the runs through the
   harness, has each criterion judged, and reports the records, the fixtures, and the pipeline and environment each
   fixture declares.
2. `resources/qualification/gates.edn`: the entry `bb qualify` finds the gate under.
3. The gate's title and the six criterion descriptions in the qualification message catalog.

## Testing Plan

1. `record-outcomes-test`: the gate is one the harness accepts, and `bb qualify` launches its namespace for its id.
2. `record-outcomes-integration-test`: the gate runs through the qualification harness, which accepts its output, and
   every criterion passes, in gate order. The scenario reports the records, each fixture it ran and the pack that
   fixture declares. It runs every fixture, so it is in `projects/data-foundry/test`.
3. `bb qualify pipeline/record-outcomes` on the committed tree.

The sink is a fake in the same process. The gate does not show how a shipped connector behaves when its service fails.

## Deployment Plan

None.

## Related Issues/PRs

Completes #2423 (tracker #2421), on top of the harness PR #3683 and the criteria PR #3684.

## Checklist

- [x] Every criterion of the issue has a result in the report.
- [x] No network, credentials or private data.
