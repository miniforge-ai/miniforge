<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test: the record outcomes gate's criteria

## Layer

Qualification, test code only: the judges of the scenario behind `bb qualify pipeline/record-outcomes`.

## Overview

One judge for each of the six acceptance criteria of #2423. A judge reads what the harness gathered, a run for each
fixture, and returns the criterion's result: its status, the fixtures it judged, their runs, and a reason when it fails.

## Motivation

Second of the three PRs that replace the single gate PR, which was over the size limit. It also closes two gaps a
review found in that PR's criteria.

## Changes in Detail

1. `record-outcomes-evidence`: reads a run: its outcomes, its totals, a stage's run and how that stage ended, a
   record's delivery, and how the run ended.
2. `record-outcomes-expected`: what the runs have to leave, worked out from the fixtures. It has the ending of a failed
   run, of a partial one and of a pipeline refused before it read anything, the totals of a run whose validator gave no
   verdict, the rules and the stage a rejection names, and the ids each run has to have under each delivery.
3. `record-outcomes-criteria`: the six judges.
4. Six reasons in the qualification message catalog.

| Criterion | Runs it judges |
|-----------|----------------|
| `:outcomes/every-record` | Every run whose validator gave a verdict, failed ones included |
| `:outcomes/by-state` | The partial run: 7 rejected, 90 delivered, 2 failed, 1 unknown, by id and in its totals |
| `:outcomes/policy` | The partial run, and two under `:require-complete` |
| `:outcomes/verdict-or-error` | The partial run; a timeout, an unreadable answer and an unregistered validator |
| `:outcomes/receipts` | The partial run, and malformed, contradictory, duplicate and missing receipts |
| `:outcomes/recovery` | The partial run, its recovery, and a second recovery whose stage says a repeat does no harm |

The exit statuses a run has to end with, 1 for a failure and 3 for a partial run, are written out in
`record-outcomes-expected`. They are not read from the code under test.

### What the review found

1. Both `:require-complete` runs could report their accepted records as delivered and pass. The policy criterion now
   checks each run's deliveries by id and in the totals. The run with a rejection has to say that no delivery was
   attempted. The run whose sink does not take every record has to say which were delivered, failed and unknown.
2. A run with broken receipts could report confirmed deliveries in its totals and pass. The receipts criterion now
   requires the totals to say that every delivery is unknown.

One check, `delivered-as-expected?`, does both for every run that reaches its publish stage.

A review of this PR found four more:

1. A run whose validator timed out or could not read its answer could report itself, its file or its Check stage as
   completed, or exit with 0, and pass. Such a run now has to end as a failure, in its result, its exit status and its
   file, with its Check stage failed as an execution error. A pipeline refused for a rule that does not exist has to
   end as a failure with exit status 1. The publish stage of the two `:require-complete` runs and of every run with
   broken receipts is held to the same: its status and the kind of its error are checked together.
2. The file of such a run could leave out `:records/total`, or give 0, and pass. Its totals are now compared whole.
3. The files of both `:require-complete` runs and of every run with broken receipts could leave out their verdict
   totals, or give ones that contradict their outcomes, and pass. In every file of judged records the verdict totals now
   have to count the verdicts of its outcomes.
4. In the file of a run whose validator timed out or could not read its answer, a record could name a rule that
   rejected it, or that rule's stage, and pass. An outcome in such a file may now name no rule.

After the third finding, each piece of the evidence was removed and then changed, one at a time, to list what no
criterion notices. That showed two more gaps of the same kind. Outside the partial run a rejection could lose the rule
that rejected it, and in no run did it have to name that rule's stage. Every rejection now has to name its rules and
their stage, and no other outcome may name a rule.

After the fourth finding the same was done for additions. Each map in the evidence was given, one at a time, each key
that a map in the same place of another run has. That showed two more gaps. The first run could name a run that it
recovers. The partial run's Check stage could complete and still name a kind of error. The recovery criterion now
requires the first run to name none. The verdict-or-error criterion requires that stage to end completed, with no kind
of error.

### What the criteria do not judge

The two lists show what is left. None of it is a claim of #2423:

1. The ids of a run and of its file, apart from the run a recovery names. Whether the file of a run other than the
   partial run and its two recoveries names a run that it recovers. The file's times, mode, version, request key and
   pipeline id were not on the lists at all.
2. `:pipeline-run/unfinished-stages` in the file. `outcomes-test` in the etl base covers it.
3. The preflight problems of a run that ran.
4. What a run sent and what the service took, where no criterion says what has to be sent. The criteria do say it for a
   run with a rejection under `:require-complete`, for a broken validator, and for both recoveries.
5. The runs of the stages no criterion names. Of a named stage, the evidence its criterion does not claim: the Check
   stage's violations outside the partial run, its rule errors outside that run and the broken validators', and receipt
   problems other than the one a broken-receipt fixture expects. A kind of error on a stage that did not fail, other
   than the partial run's Check stage.
6. A delivery that a rejected record's outcome has from a stage other than the publish stage.

## Testing Plan

`record-outcomes-criteria-integration-test`:

1. Every criterion passes on what the runs left, and gives no reason.
2. Each result has its criterion's id, the fixtures it judged, and the runs of those fixtures only.
3. 84 changes to that evidence each fail the criterion that judges them, with a reason. Among them: a record never sent
   reported as delivered, totals that confirm a failed delivery, and totals that confirm deliveries after a broken
   receipt.
4. Two more changes, made alike in the run and its two recoveries, fail the every-record criterion: no processing
   totals, and totals that say every record failed.
5. Two changes to the verdict totals, made in the file of each of the nine runs whose rules gave a verdict, fail the
   every-record criterion: no verdict totals, and one accepted record more than the outcomes have.

Every check a judge makes has a change that only that check refuses. To find the gaps, each check was removed in turn
and the test run again. For a check that compares a stage's status and the kind of its error, each half was removed as
well. 14 of the changes and the test of point 2 were added for checks whose removal no test had noticed. The verdict
totals check took over two cases that only the check of a record's ids or of a verdict's kind had refused, so each of
those two checks has a new case of its own.

Gathering the evidence runs every fixture. That took 440 ms when measured in a JVM that had run the fixtures once
already, over the 100 ms limit for a test in a component or base, so the test is in `projects/data-foundry/test`.

## Deployment Plan

None.

## Related Issues/PRs

Part of #2423 (tracker #2421). Builds on the harness PR; the gate PR builds on this one.

## Checklist

- [x] Every criterion of the issue has a judge.
- [x] Every judge fails on wrong evidence.
- [x] No production code changes.
