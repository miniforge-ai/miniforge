<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test: run the strict-preflight gate fixtures and record what happened

## Overview

The fixtures and runs behind the `pipeline/preflight` qualification gate
for #2422. Every fixture runs through the pipeline runner. The four named
faults and the validate pass-through control also run through the ETL
entry point; the other refusals, the spawned-stage cases and the rule
fixtures run through the runner only. Each run's result is plain data:
connector calls, preflight problems, stage runs, receipts, rule errors,
quality-report counts with each rejected record's index, and whether
anything was published. The shipped Data Foundry packs are validated, and
the user guide and pack files are read for the config hash. A follow-up PR
judges this data against the #2422 acceptance rows and registers the gate.

## Motivation

The code for #2422 landed in #2444, #2446, #2448, #2452, #2454 and #2470.
What is still open is gate evidence: a repeatable run tied to a build,
with the injected faults and the observed state recorded. This PR is the
recording half. It is split from the judging half to keep each PR under
the 600-line budget.

## Changes in Detail

All in `bases/etl/test/ai/miniforge/etl/qualification/`:

1. `preflight-fixtures`: plain-data fixtures with fixed ids and names, so
   the fixture hash is stable.
   1. Faults preflight must refuse: an unresolved transform, an unresolved
      spawn fn, an unknown quality rule, a validator with no rule pack, a
      transform-family stage with no processing, and a sink bound to a
      source-only connector.
   2. Controls that must run: a resolved transform; declared pass-through
      on a normalize stage, a validate stage and a spawned child; a rule
      that accepts every record and one that rejects the first. Each rule
      control lists the record indexes it rejects (`:fixture/rejected`).
   3. Faults only a run can show: a spawned child with no processing, and
      rules that throw, throw `AssertionError` or return a malformed
      verdict. The check fns are named and keyed by `:fixture/rule`.
2. `preflight-pipelines`: builds the pipeline and context the runner
   executes, and the pipeline EDN and file env the ETL entry point loads.
   Every pipeline is ingest, middle, publish.
3. `preflight-runs`:
   1. Through `pipeline-runner/execute-pipeline`, recording connectors log
      connect, extract, publish and close.
   2. Through `etl.runner/run-pack`, file connectors read a small input and
      write one output file per fixture; the file's existence shows whether
      the sink ran.
   3. Validates each shipped pack and lists any pipeline under
      `packs/data-foundry` the fixture list leaves out.
   4. `config` returns the registered names and the text of each shipped
      pack and the user guide, for the config hash.
   5. `workspace-root` finds the directory holding `workspace.edn`.
4. `preflight-observe`: runs every fixture and gathers the result.

## Testing Plan

1. `preflight-runs-test`:
   1. An unresolved transform is recorded as refused, with its problem by
      stage id, nothing scheduled and no connector call.
   2. The resolved control records one connect, extract or publish, and
      close per connector, and every stage completed.
   3. Pass-through receipts (spawned child and ETL validate stage), rule
      errors with their kind, and ETL publishes reach the summary.
   4. Every shipped pack validates, none is unlisted, and the config holds
      each pack's and the user guide's text.
   5. The temp directory is gone after `with-temp-dir`.
   6. The accepting and rejecting rule controls record different quality
      reports: total, passed and failed counts, and the rejecting rule's
      violation on record 0.

## Deployment Plan

None. Test code only.

## Related Issues/PRs

Gate evidence for #2422 (tracker #2421). Stacked on #2578. The criteria,
scenario and `gates.edn` entry follow in #2738, stacked on this one.

## Checklist

- [x] Fixtures are plain data with fixed ids.
- [x] Each fault and control runs on the path the gate judges it on.
- [x] The recorded runs are plain data the qualification report can hold.
