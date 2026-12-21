<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: what a resumed pipeline run needs from its store

## Layer

1. `ledger-store`: its refusals also name the file of a record that is missing or does not fit.
2. `pipeline-run-store`: reading back, retry times and refusals. Nothing uses the store yet.

## Overview

A resumed run can read what every ended stage left behind, in order. A failed stage can wait for its next attempt. A
refusal about a file names the file and what is wrong with it.

## Motivation

Fourth part of #2424. The pipeline runner is the store's first user, and these are the parts it lacked.

## Changes in Detail

1. `ended-results`: `[[stage-id result] ...]` for each stage that ended, in that order. A stage that ended `:unknown`
   has a nil result. One result that cannot be read makes the whole answer an anomaly.
2. `end-attempt` takes a `:retry-at`. The stage is then pending again and keeps that time until it starts. Only a
   transient failure may have one. The store does not refuse an earlier start: the owner waits. It has to start a
   waiting stage sooner when the run is cancelled, so that the stage ends.
3. `start-run!` replaces an unfinished run in which no stage ever started. Nothing had happened in it, so nobody has
   to choose between resuming and replacing it.
4. Four new reasons say which file the ledger could not read or write, and why: `:record/unreadable`,
   `:record/not-written`, `:result/unreadable` and `:result/not-written`. Before, the caller got the ledger's own
   anomaly. For a result they also have the revision of the record that is missing or does not fit.
5. The ledger gave only the revision for such a record, and only the key for a state file that holds another run. It
   now gives the path too.
6. A refusal keeps what the ledger said of a write that it could not undo, under `:undo`: a later read may return
   that write. A result that is missing, or is not the one its run recorded, is refused with the directory of the
   execution's results and the newest record of the attempt that is still there.

## Testing Plan

1. `result-test`: results come back in the order the stages ended, with nil for an unknown one. A deleted file makes
   the answer an anomaly.
2. `transition-test`: a stage that waits is pending, keeps the stages after it pending, and survives a change of
   owner. A permanent failure with a retry time is refused.
3. `result-test` and `journal-ledger-test`: one of several records is deleted or changed. The refusal has the path and
   the revision of the one that does not fit.
4. `store-test`: an untouched run is replaced and a started one is not. A cut state file is refused with its path and
   the reader's message.
5. `store-test`: a refused write whose undo failed keeps the ledger's account of it. `result-test`: a changed or deleted
   last record, and a deleted sole one, are refused with the directory and, when there is one, the newest revision.

## Deployment Plan

None.

## Related Issues/PRs

Part of #2424 (tracker #2421), on top of #3005. The runner's journal follows.

## Checklist

- [x] A result that cannot be read is never skipped.
- [x] A refusal about a file that cannot be read or written names the file.
