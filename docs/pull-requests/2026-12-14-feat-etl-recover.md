<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: mf etl run --recover

## Layer

1. `bases/etl`: reading an earlier run's file, and the option.
2. `bases/cli`: passing the option on.
3. `projects/data-foundry`: the integration test of a whole recovery.

## Overview

`mf etl run <pack> --env <env> --recover <run-id>` goes on from an earlier run. It reads the file that run left beside
the pipeline, and sends only the records it did not deliver.

## Motivation

Seventh part of #2423. The runner can go on from an earlier run; this lets a person ask for it.

## Changes in Detail

1. `etl.outcomes`:
   1. `earlier-run` finds the file from the run's id, which must be a UUID, so it cannot name a file elsewhere. A file
      that is missing, unreadable or holds no run is refused. So is one that holds another run than the one named:
      that run's deliveries would be taken for this one's.
   2. The file now holds the request key the run was admitted under.
2. `etl.runner` takes the id under `:outcomes/recover` in its context. It admits the pipeline under the earlier run's
   request key. The default key is the pipeline's path as typed, and another spelling would give the pipeline another
   id.
3. `etl.report` ends the summary with the option and the id when some record can be sent again.
4. `bases/cli` passes `--recover` to the JVM command. Both commands read the id as text. By default the argument parser
   reads `false` and `nil` as data, and either would start a new run.
5. `docs/user-guide/pipeline-stages.md`: a section on recovering a run.

## Testing Plan

1. Through `run-pack` on local files, with the pack of `recover-fixtures`:
   1. `recover-integration-test`, in `projects/data-foundry/test`. Each of its two tests runs the pack twice, and each
      took 100 ms or more in one of seven timed runs, so they are integration tests:
      1. One sink takes the records and the second cannot be opened. After a recovery, the first file has each record
         once and the second has them all. The cursor moves only then.
      2. An earlier run with its own request key is found again.
   2. `recover-test`, in the base: text that is no id and a run without a file are refused. So is a file that is cut
      short, holds no run, holds another run or has damaged outcomes. Each of the first five is refused with its own
      message, and nothing is published.
2. `report-test`: the hint appears when a record can be sent again. It does not when the only open delivery is
   unknown, or when the outcomes were kept in no file.
3. `etl-run-test`: the CLI passes the option and returns the JVM command's exit status. It passes `false` and `nil` on
   as text.
4. `main-options-test`: so does the JVM command, and `--recover` without an id is refused.

## Deployment Plan

None. Files written before this change have no request key; recovering them works when the pipeline's path is typed
the same way.

## Related Issues/PRs

Part of #2423 (tracker #2421), on top of the run recovery PR. The 100-record gate follows.

## Checklist

- [x] The option sends only what is undelivered.
- [x] A run that cannot be recovered is refused before any connector opens.
- [x] The guide says what happens to an unknown delivery.
