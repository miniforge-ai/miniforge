<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: a run can go on from one that left deliveries open

## Layer

`pipeline-runner`: the publish stage, the scheduler and the run follow the recovery rules.

## Overview

`execute-pipeline` takes an earlier run of the same pipeline under `:pipeline-run/recovers`. It runs the pipeline
again from its sources, but a publish stage does not send a record the earlier run delivered. The finished run
accounts for the records of both.

The rules are in the two PRs below this one: #3620 says which validate stage made a rejection, and #3636 has the
`recovery` namespace. This PR calls them from the stages and the run.

## Motivation

Sixth part of #2423, which asks for a recovery that retries only unresolved deliveries, and leaves confirmed ones and
the final totals as they were. Until now the only way to deliver two failed records was to run everything again, and
send the other ninety a second time.

## Changes in Detail

1. `connector-stage`:
   1. `execute-publish-stage` asks `recovery/due` which records are due and which earlier deliveries stand.
      `publish-due!` sends the sink only the due records, in `:publish/datasets` too.
   2. A stage with nothing due does not open its connector (`without-sink`). Its result is made from the deliveries
      that stand (`kept-result`).
   3. A stage that writes its whole target each time ignores the earlier run (`earlier-outcomes`, by
      `recovery/rewrites?`). Given only the open records, it would lose the others.
2. `delivery`: `publish-outcome` takes the kept deliveries and counts them as the stage's own, also when the sink
   gives no account. Under `:require-complete` a recovery therefore completes only when every delivery of both runs
   succeeded. `accounted` is public, for the stage that opens no sink.
3. `scheduler`: `inputs-of` adds to a publish stage's inputs the earlier run's rejections that still hold
   (`recovery/rejections-not-lifted`), and takes the records they name out of its records and datasets. The stage
   that rejected such a record would have kept it out; that stage may not be in this run.
4. `run`:
   1. `execute-pipeline` refuses a run that cannot go on from the earlier one (`recovery/problem`), before preflight.
   2. `outcomes-by-record` joins the outcomes of both runs (`recovery/outcomes-after`) and puts the earlier run's id
      in the new run, under `:pipeline-run/recovers`.
   3. `failure` fails a run whose outcomes show too few deliveries at some publish stage. That happens when a spawn
      function asked for the stage in the earlier run only. It also happens when a stage that writes its whole
      target wrote over what the earlier run delivered and its sink did not confirm the write. The message names
      the stages and says that records are not delivered there, or not known to be; it does not say why. Under
      `:require-complete` it also fails a run that keeps a record no stage finished with, one the source no longer
      returns. Under `:allow-partial` that record makes the run `:partial`.
   4. `failure` also asks `recovery/kept-from` about a publish stage of the earlier run that this run does not
      have. Such a stage cannot refuse to publish beside a rejection. So under `:require-complete` the run fails
      when a rejection may have kept its record from that stage, and names the stage.
5. Two messages, one for each of those failures.

A run without an earlier one behaves as before.

## Testing Plan

1. `recovery-test`, through `execute-pipeline`, checks what the sink was given in each case:
   1. Of four records, delivered, rejected, failed and unknown, only the failed one is sent.
   2. The unknown one is sent too when the stage says a repeat does no harm.
   3. A recovery that fails can be recovered, and the confirmed record is never sent again.
   4. With nothing due, a sink that cannot be reached is not asked. Under `:require-complete` the stage then fails on
      the unknown delivery that stands.
   5. A record the source no longer returns stays open, and fails a `:require-complete` run.
   6. A stage that overwrites gets every accepted record, and so does a sink that writes a whole output each time.
   7. A rejected record the source no longer returns is still counted. Under `:require-complete` it stops publication.
   8. A stage that overwrites, but fails before it calls its sink, leaves the earlier deliveries as they were.
   9. A recovery that reads only rejected records fails, unless the earlier run had published some.
   10. A publish stage that is not spawned again leaves its failed record open, so the run fails and names the stage.
       So does a record that a rule kept from that stage, when the run must be complete: an earlier run under
       `:allow-partial` published one record through a spawned stage and rejected another, and the recovery
       reads nothing. Under `:allow-partial` that recovery is `:partial`.
   11. A record read again whose check fails keeps its rejection, so a third run without it publishes nothing. A
       rejection by a stage that the run does not have also holds. Under `:allow-partial` the sink is then given
       the other records only, in its records and its datasets.
   12. With two checks in a row, a rejection by the second holds while that check gives no answer, though the first
       accepts the record.
   13. A record that a transform drops before its check keeps its rejection, because the check did not see it again.
   14. A rejection on a branch of its own does not hold back the publish stage of another branch.
   15. A record whose transform failed, and that the source no longer returns, keeps the recovery from completing.
   16. Deliveries that stand count as the stage's own: one that stays unknown fails the stage under
       `:require-complete`, and they are listed when the sink gives no account of the record that was due.
   17. A run that cannot be recovered is refused before any stage runs, in eleven cases.
2. I broke the code of this PR in 23 places, one at a time, such as handing on no earlier rejection, sending every
   record again, and dropping the kept deliveries. Each fails a test. Two passed unnoticed until test 1.16.
3. The runner's other tests pass unchanged, apart from the shared fixtures.

## Deployment Plan

None. Nothing sets `:pipeline-run/recovers` until the command does.

## Related Issues/PRs

Part of #2423 (tracker #2421), on top of #3620 and #3636. The command's `--recover` option follows in #3024.

## Checklist

- [x] A confirmed delivery is not sent again.
- [x] An unknown delivery is not sent again unless the stage allows it.
- [x] Every record of both runs is accounted for.
