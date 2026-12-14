<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: what a resumed pipeline run needs from its store

## Layer

`pipeline-run-store`: reading back, retry times and refusals. Nothing uses the store yet.

## Overview

A resumed run can read what every ended stage left behind, in order. A failed stage can wait for its next attempt. A
refusal about a file names the file and what is wrong with it.

## Motivation

Fourth part of #2424. The pipeline runner is the store's first user, and these are the parts it lacked.

## Changes in Detail

1. `ended-results`: `[[stage-id result] ...]` for each stage that ended, in that order. A stage that ended `:unknown`
   has a nil result. One result that cannot be read makes the whole answer an anomaly.
2. `end-attempt` takes a `:retry-at`. The stage is then pending again and keeps that time until it starts. Only a
   transient failure may have one.
3. `start-run!` replaces an unfinished run in which no stage ever started. Nothing had happened in it, so nobody has
   to choose between resuming and replacing it.
4. Four new reasons say which file the ledger could not read or write, and why: `:record/unreadable`,
   `:record/not-written`, `:result/unreadable` and `:result/not-written`. Before, the caller got the ledger's own
   anomaly.

## Testing Plan

1. `result-test`: results come back in the order the stages ended, with nil for an unknown one. A deleted file makes
   the answer an anomaly.
2. `transition-test`: a stage that waits is pending, keeps the stages after it pending, and survives a change of
   owner. A permanent failure with a retry time is refused.
3. `store-test`: an untouched run is replaced and a started one is not. A cut state file is refused with its path and
   the reader's message.

## Deployment Plan

None.

## Related Issues/PRs

Part of #2424 (tracker #2421), on top of the stage results PR. The runner's journal follows.

## Checklist

- [x] A result that cannot be read is never skipped.
- [x] Every refusal about a file names it.
