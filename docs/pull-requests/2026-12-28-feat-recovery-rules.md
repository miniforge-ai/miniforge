<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: the rules for going on from a run that left deliveries open

## Layer

`pipeline-runner`: the rules of a recovery, as functions of an earlier run's record outcomes. No stage calls them
yet.

## Overview

A run will be able to go on from an earlier run of the same pipeline: it reads its sources again, and a publish
stage does not send a record the earlier run delivered. This PR has the rules for that, and their tests. It
builds on the PR before it, in which a rejected outcome lists its rules by validate stage. The runner follows
the rules in the next PR, #3023, which both were split from to stay under the PR size limit.

## Motivation

Sixth part of #2423, which asks for a recovery that retries only unresolved deliveries, and leaves confirmed ones
and the final totals as they were.

## Changes in Detail

1. `recovery`, a new namespace:
   1. `due` splits a stage's records into those to send and the earlier deliveries that stand. A record is kept
      when it was delivered. It is also kept when its delivery is unknown, unless the stage's config has
      `:publish/repeatable? true`.
   2. `rewrites?` says whether a stage writes its whole target each time: its sink is handed another mode than
      `:append`, or has the protocol `WholeOutputSink`, as the pipeline-output connector does. Given only the open
      records, such a stage would lose the others. Only `:append` is known to add: the file sink replaces its
      file for every other mode, also for a `:publish-mode` written as `nil`.
   3. `outcomes-after` joins the outcomes of both runs. An earlier delivery stands wherever this run made none,
      with what the sink said went wrong, and a record the source no longer returns keeps its earlier outcome.
      A stage that writes its whole target replaces its earlier deliveries, and their errors, only when it
      called its sink. An earlier outcome that told only of such stages then goes. It stays when the record was
      rejected, when no stage finished with it, when it had no delivery, or when another stage delivered it.
      The write is confirmed when the sink's receipts account for every record it was given, and it delivered
      one of them or was given none: an empty target is written too. When nothing confirms the write, nothing
      is known of the target: what the stage delivered before becomes unknown, and no outcome goes. That is so
      when the sink threw, returned an anomaly or left a record out of its receipts, also with no record to
      send, and when its receipts say that it delivered none of the records. It is also so when the sink
      answered no records without a list of receipts.
   4. A rejection stands until the stage that made it has judged the record again. A stage has judged the
      records that the stages before it produced, once its run has a quality report. So the rejection also
      stands when the record was read again but an earlier stage used it up, or when the stage failed.
      `outcomes-after` keeps such a rejection beside this run's own, with its rules, which the outcome lists by
      stage name under `:rule/stages`.
   5. `rejections-not-lifted` gives a publish stage the rejections that stand and concern it: those made by a
      validate stage before it, and those made by a stage that this run does not have, such as a spawned stage
      that was not spawned again. One missing stage is enough, whatever the record's other stages are.
   6. `kept-from` covers the publish stage that is itself missing, as a spawned one that was not spawned again:
      no stage of the run can then refuse to publish beside a rejection. When every record is asked for and a
      rejection may have kept its record from such a stage, the rule names the stage, so the run can fail. A
      spawned stage depends on the stage that spawned it and on no other. So a rejection may have when its
      stage spawns, when a stage that spawns depends on it, or when the run does not have its stage either. A
      rejection on a branch that spawns nothing does not count.
   7. `problem` refuses a run of another pipeline or version, one without outcomes, and a pipeline without a
      record id. It also refuses outcomes that are damaged, as a file's may be. Otherwise a lost delivery state
      would send the record again.
2. `delivery`: `publish-outcome` marks a stage result with `:publish/accounted? true` when the sink's answer
   lists receipts that account for every record. The stage's status cannot say this: a stage whose spawn fails
   after the write has failed as well, and it keeps the mark. An answer without a list of receipts passes the
   receipt check when there were no records; it completes the stage as before, without the mark.
3. `publication`:
   1. `left-open` names the publish stages whose deliveries do not meet the policy.
   2. `unprocessed` counts the records no stage finished with, when the policy asks for every record.
   3. `run-status` counts such a record as left out. A run whose stages all completed has none today; only a
      recovery keeps one, from the run it recovers.
   4. `sink-mode` is the mode a publish stage hands its sink. The stage and `rewrites?` both read it there, so
      they cannot differ. The stage hands on what it did before.

## Testing Plan

1. `recovery-rules-test`, new, calls the rules with outcomes written out in the test:
   1. Of a delivered, a failed and an unknown record, only the failed one is due. The unknown one is due too
      when the stage says a repeat does no harm. A record this run did not read keeps its delivery.
   2. A stage that overwrites, and a sink with `WholeOutputSink`, are given everything. So is a stage whose
      mode is written as `nil` or is one of the sink's own. A stage with no mode or `:append` is not.
   3. Each of the four refusals of `problem` says why.
   4. A rejection holds for a publish stage after its validate stage, and for a stage the run does not have,
      also when the record has another stage that the run does have. It holds when the record was read again
      and a transform before the validate stage used it up, and when the validate stage ran without a report.
      It does not hold on another branch, even when a transform before the publish stage has the validate
      stage's name. It is lifted once the stage has judged the record.
   5. After a recovery: an earlier delivery stands; a rejection goes when its stage judged the record again,
      and stays for the stage that did not, beside a new rejection; a record that was not read is kept. A sink
      that wrote its whole output replaces its earlier deliveries, but a record that no stage finished with
      stays.
   6. When a stage writes its whole target again: its deliveries and their errors go, while another stage's
      delivery, a rejection and a record without a delivery stay. A stage that did not get to its sink
      replaces nothing. A sink that gave no account leaves the stage's earlier deliveries unknown, with or
      without a record to send, and so does one whose receipts say that it delivered none, or one that
      answered no records without a list of receipts. A sink that delivered one record of two has written
      the target, and so has one that wrote an empty target before the stage's spawn failed. A delivery this
      run did not attempt keeps the earlier one, with the sink's error.
   7. `left-open`, `unprocessed` and `run-status` answer for a record that was kept.
   8. `kept-from` names a publish stage the run does not have when the stage that rejected a record spawns,
      when a stage that spawns depends on it, and when the run does not have it. It names none for a rejection
      on a branch that spawns nothing, without a rejection, when some records will do, or when the run has the
      stage. An ingest stage with the missing stage's name does not hide it.
2. `delivery-test` checks the mark through `execute-stage`: it is set when the sink's receipts account for the
   records, also for an empty list of receipts and after a failed spawn. It is not set when the sink gave no
   account, or answered no records with `nil`, `{}`, no list or something that is no map. It also checks the
   mode a stage hands its sink: `:append` without one, and what is written otherwise, a `nil` too.
3. I broke the rules in turn, 47 ways, the reading of the mode in two, and the mark in five. Each time one of
   these tests failed.
4. The runner's other tests pass unchanged.

## Deployment Plan

None. Nothing calls the rules until the runner does, and nothing sets `:pipeline-run/recovers` until the command
does. Every publish stage result carries the mark from now on; nothing reads it until then.

## Related Issues/PRs

Part of #2423 (tracker #2421). #3023 follows with the runner, then #3024 with the command's `--recover` option.

## Checklist

- [x] The rules are pure functions of the earlier run's outcomes.
- [x] Every rule has a test that fails when the rule is broken.
- [x] A run without an earlier one returns what it did before.
