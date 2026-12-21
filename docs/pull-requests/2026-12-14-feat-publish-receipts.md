<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: a publish stage completes only when its sink acknowledges every record

## Layer

1. Connector contract: the result of `SinkConnector/publish`.
2. The two sinks in this repository.
3. `pipeline-runner`'s publish stage.

## Overview

A sink now returns one receipt per record instead of two counts. The runner checks that the receipts account for every
record and lists each delivery on the stage run. The stage completes only when all were acknowledged.

## Motivation

The first change of contract for #2423. A publish stage completed on any answer that was not an anomaly. A sink that
reported 2 of 93
records as failed still gave a completed run. Counts also cannot say which records failed.

## Behavior changes

1. A run whose sink reports a failed or unknown record now fails. Before, it completed.
2. `SinkConnector/publish` returns `{:publish/receipts [...]}`. `connector/publish-result` takes receipts; the
   two-count form is gone. A sink written against the old contract still writes, but its stage fails because every
   receipt is missing.
3. A publish stage that fails after records went to the sink is a `:permanent-failure`, whatever the anomaly says about
   retrying. Running it again could write records twice.

## Changes in Detail

1. `connector`:
   1. `receipt`: the `Receipt` schema, constructors and `check-receipts`. It returns the receipts by record id, or an
      `:invalid-input` anomaly that names each malformed, duplicate, contradictory, unrequested or missing receipt.
   2. `deps.edn` names `messages`, which the component already used, and `malli`.
2. `connector-file` and `connector-pipeline-output` write every record or none, so they acknowledge every id.
3. `pipeline-runner`:
   1. `delivery`: numbers the records, calls the sink and turns its answer into deliveries. Ids declared by the pipeline
      come in the next PR.
   2. `connector-stage` uses it. `stage-exec` treats a failure with deliveries as permanent.
   3. A connector's anomaly fails its stage in either shape the repository has: with a category, or with a type.
      Before, one with only a type counted as a connection or as extracted data.
   4. `spawn`: a stage whose spawn function fails keeps its deliveries, so the records are not sent again. Its rejected
      records are counted before the spawn, since a failed stage has no records left to count.
4. `docs/user-guide/pipeline-stages.md` describes the contract.

## Testing Plan

1. `receipt-test`: accepted answers, each kind of problem, and answers with no receipts at all. Something other than a
   list under `:publish/receipts` is malformed, even with no records.
2. `delivery-test`, through the runner's interface:
   1. One receipt of each status gives one delivery of each state, in the records' order, and the stage and run fail.
   2. A missing receipt, bare counts, an anomaly and an exception each leave every delivery unknown, with no retry
      suggested.
   3. A sink that does not connect has no deliveries, and the stage may be retried.
   4. A sink that refuses an empty batch fails the stage.
   5. A publish stage whose spawn function throws keeps its deliveries, with no retry suggested.
3. The sinks' own tests check that they acknowledge the ids they were given.
4. `stage-inputs-test` checks that its runs complete, so its sink must answer with receipts.

## Deployment Plan

A third-party sink must return receipts before it is used with this version.

## Related Issues/PRs

Part of #2423 (tracker #2421), on top of the connector file strata PR. Record ids, the publication policy, the rejection
artifact and recovery follow.

## Checklist

- [x] Unknown delivery is never reported as delivered.
- [x] Malformed, contradictory, missing and duplicate receipts fail the stage.
- [x] Both sinks in this repository return receipts.
