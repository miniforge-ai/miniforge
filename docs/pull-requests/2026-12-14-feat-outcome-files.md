<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: a file that says what became of each record

## Layer

1. `pipeline-runner`: sink errors in the record outcomes, and their totals.
2. `bases/etl`: the outcomes file, the command's summary and its exit code.

## Overview

`mf etl run` writes each run's record outcomes to a file beside the pipeline, for a pipeline that declares a record id.
It prints how many records were rejected, delivered, failed or unknown. A partial run has its own message and exits
with 3.

## Motivation

Fifth part of #2423, which asks for a saved outcome for every record and a rejection artifact for a partial run. Until
now the outcomes were only in the result, so they were lost unless the caller passed `--out`. The command printed the
same line for a partial run as for a complete one.

## Changes in Detail

1. `pipeline-runner`:
   1. An outcome has `:delivery/errors` when a sink said why it did not take the record.
   2. `record-counts` totals the outcomes by processing, verdict and delivery. The command and the file both use it.
2. `etl.outcomes` writes `<pipeline-dir>/.outcomes/<pipeline-filename>/<run-id>.edn`, and forces it to disk.
   1. Each run has its own file, so a later run does not replace what an earlier one left out. Nothing deletes them.
   2. A failed run leaves its file too, with the stages that did not complete and their errors.
   3. A file that cannot be written fails the run. A run that had already failed keeps its own error first.
3. `etl.runner` writes the outcomes before the cursors. A record the run left out is not read again once the cursor
   moves past it. If its outcome could not be saved, the cursor stays where it was.
4. `etl.report` holds the summary and the exit codes, taken out of `etl.main`. That brings `etl.main` from four layers
   to three.
5. `.gitignore` covers `.outcomes`, as it does `.cursors`.

## Behavior changes

1. `mf etl run` exits with 3, not 0, when the run ended `:partial`. Only a pipeline that declares `:allow-partial` can
   end so; of the shipped packs, that is risk-data.
2. A run of a pipeline with a record id needs write access to the pipeline's directory.

## Testing Plan

1. `outcomes-test`, through `run-pack` on local files:
   1. A partial run and a refused one each leave a file with both records, the rule and the totals.
   2. With a plain file in the directory's place, the run fails, keeps its own error, and the cursor does not move.
   3. Without a record id nothing is written. A caller's print limits do not cut the file.
2. `report-test`: the exit code and the summary for each way a run can end.
3. `record-outcomes-test`: a sink's error reaches its record's outcome, and the totals add up.

## Deployment Plan

A script that runs risk-data and treats any non-zero exit as a failure should accept 3.

## Related Issues/PRs

Part of #2423 (tracker #2421), on top of the publication policy PR. Recovery of undelivered records reads this file
next.

## Checklist

- [x] Every record of a run is accounted for on disk.
- [x] A partial run is told apart from a complete one by its message and its exit code.
- [x] No cursor moves past a record whose outcome was not saved.
