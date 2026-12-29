<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(etl): a pack's run is kept on disk, and another process can go on with it

## Layer

Base `etl`: `etl.execution` runs every pack as a durable run. It calls `etl.runs` (#3707), which calls
`etl.code-pin` (#3713), and the journal of `pipeline-runner` (#3706). The options of `etl run` that name what to
do with an unfinished run come in the PR after this one.

## Overview

`runner/run-pack` now owns its run in a store beside the pipeline, in `.runs`, from before the first stage until
the run's outcomes and cursors are on disk. A process that dies in between leaves the run unfinished. The next
run of the same pack with the same environment is then refused, unless its context says to resume the run or to
replace it. A resumed run runs no stage again that had ended. A run reads its pipeline's watermark only once it
owns the run.

## Motivation

Part of #2424: a run survives its process. #3706 gave `pipeline-runner` a journal and a replay, #3707 the
ownership of a run by one process, and #3713 the pin of the code that may resume it. Nothing called them from a
pack's run until now.

## Changes in Detail

1. `etl.execution`: `execute!` runs every plan as a durable run.
   1. It owns the run with `runs/own!` before any stage runs, and releases it in a `finally` when it is done. A run
      that this process may not own fails with the store's refusal and runs no stage: another process has it, a
      process died during it and the context says neither `:resume` nor `:replace`, or its plan or code changed.
   2. The owned run goes to the worker in its context, under `:pipeline-run/owned`. The runner of #3706 writes each
      stage's start and end to it, and does not run a stage again that had ended.
   3. `with-pinned-earlier-run`: a run that goes on from an earlier run (`:outcomes/recover`) and is then resumed
      still goes on from that run, though the resuming caller names none. The id is the one the store pinned when
      the run began. When that run's outcomes cannot be read, the resumed run fails before any stage.
   4. `keep-run!` writes the record outcomes, then the cursors, and only then records with `runs/end!` that the run
      ended. A process that dies anywhere before that leaves a run that can be resumed.
   5. A result with `:journal/anomaly`, which the runner gives when the store could not follow the run, leaves no
      outcomes, no cursors and no end. The run may be another process's by then.
   6. The result has `:run/unfinished? true` when the run is not over and the next plain run would wait for it,
      and `:run/resumed-stages`, the number of stages that had ended before, when it was resumed. A result
      without a run gets the mark too, when some stage of the run had started: a resumed run whose watermark or
      earlier run cannot be read, or a backend that gave no result. `runs/end!` reads that from the owned run's
      state, by the store's own test for an unfinished run. A run that started no stage gets no mark, since the
      next plain run replaces it.
   7. `as-owned` reads the pipeline's watermark once the run is owned. `run-pack` read it before ownership, so
      another run could save a newer watermark and end in between, and this run would then read again what that
      run had delivered.
2. `etl.outcomes`: `keep-outcomes!` writes the run's file in the place of one that an earlier process of the same
   run left (`write-again!`). Before, the file had to be new, so a resumed run could not write it. A file that
   cannot be written now marks the result `:run/unfinished? true`.
3. `etl.cursors`: a watermark that cannot be written marks the result `:run/unfinished? true`.
4. `runner/run-pack`: the docstring says what the context's `:runs/unfinished` and `:runs/directory` do. It no
   longer says that running a pack again under the same key runs it again. `run-pack` no longer reads the
   watermark; `execute!` does (1.7).
5. `.gitignore`: `**/.runs/`, as for `.outcomes` and `.cursors`.
6. What changes for a caller of `run-pack` or `mf etl run`:
   1. Each run writes a `.runs` directory beside the pipeline file. It holds the admitted plan and each stage's
      result, the records included, until the next run of the pack replaces it.
   2. While a process runs a pack with an environment, a second process that starts the same pair is refused.
      Before, both ran.
   3. After a process died during a run, a plain run of the pack is refused until the context says
      `:runs/unfinished :resume` or `:replace`. The message names the options `--resume` and `--replace`, which
      `mf etl run` gets in the next PR; until then only a caller of `run-pack` can say either. `:resume` for a
      pack that has no unfinished run is refused too.
   4. A run whose outcomes or cursors could not be written stays unfinished and is resumed the same way. Before,
      the next run began anew.
   5. A run that completed, failed, was cancelled or ended partial is recorded as ended and does not stop the
      next run.
   6. A pack in a directory that takes no writes no longer runs as it is: the run store refuses it
      (`:store/lock-failed`) before any stage. With `:runs/directory` naming another place it runs. Measured with a
      full-refresh pack without a record id, which wrote nothing beside its pipeline before.
   7. The first run of a process reads the process's code pin, which hashes its loaded sources and the archives
      of its classpath: 972 ms measured on the classpath of `mf etl` (#3713). Each stage's start and end are
      forced to disk before the run goes on.
7. `etl.runs`, which #3707 added:
   1. `own!` with `:resume` only goes on with an unfinished run. With no run of the plan in the store, or one that
      has ended, it is refused (`:run/nothing-unfinished`) and begins no run. #3707 began a new run there, so a
      resume that looked under another key than the run's ran the pack from its start: see 8.2. A run whose
      process died before any stage started is resumed as it is, with no stage ended. #3707 began another run
      in its place.
   2. The store beside a pipeline is beside the file that a link leads to (`getCanonicalFile`), as the pack's
      request key is since #3719. Before, a link to the pipeline's file in another directory gave the same key
      and another store: two processes could run the pack at once, and a resume through the link found no run.
8. Limits that stay:
   1. A resumed run binds its plan again, in the resuming process. The store compares the plan with its
      environment as written, so it does not notice a `${VAR}` placeholder that now stands for another value:
      the stages that had ended are not run for the new value, and the stages still due use it. The store keeps
      no resolved value, because one may be a credential and the environment's format does not say which are.
   2. A run that goes on from an earlier run is admitted under that run's key. When that is not the pack's own
      key (the earlier run had a caller's own key, or the pack's files have moved since), the run is found
      unfinished only by a context that names the earlier run again. `:resume` without it is refused. A plain run
      begins a new run, as it did before this PR.
   3. Outcomes and cursors are kept beside the pipeline's path as written, as on `main`. A link to the pipeline
      in another directory has its own.
9. Not in this PR: the options of `etl run` and the report's lines (next PR), a retry of a failed stage inside one
   run, and the user guide.

## Testing Plan

1. `durable-run-integration-test`, new, ten tests. Each runs the three-stage pack of `recover-fixtures` more
   than once through `runner/run-pack`, on local files in a directory of its own. They took 255 to 970 ms, so
   they are in `projects/data-foundry/test`. A process that dies is one that throws an `Error` where it would
   write the cursors, once every stage has ended.
   1. A run whose process died is refused with the run's id and runs no stage. Resumed, it ends, leaves its
      outcomes and cursors, reports three resumed stages and runs no stage again. A second `:resume` is then
      refused, since no run is unfinished, and runs no stage.
   2. `:replace` gives the run up and runs every stage again.
   3. A run that completed, one that failed at a sink and one that was cancelled do not stop the next run.
   4. A run whose watermark could not be written fails, marked as not over. Resumed once it can be written, the
      same run ends.
   5. A run whose journal the store could not write leaves no outcomes and no cursors and is marked as not over.
      Resumed, the same run ends.
   6. A resumed recovery goes on from its earlier run, though the resume names none.
   7. A resumed recovery whose earlier run's outcomes are gone fails for that reason and runs no stage.
   8. The pack's path written another way names the same run. So does the pipeline's file reached through a
      link in another directory, and its run is kept beside the file. Another environment file names another run.
   9. A recovery of a run admitted under another key, here the pipeline's path as written, which was a pack's
      key before #3719: resumed without naming that run it is refused and runs no stage. With the run named
      again it goes on and runs no stage again.
   10. A run that ends between another run's start and its ownership: the later run goes on from that run's
       watermark and reads no record. The test runs the pack to its end inside the call that owns the later run.
2. Two existing tests gain an assertion: outcomes that cannot be written, and a watermark that cannot be written,
   mark the result as not over. In `runs-integration-test`, the test of `:resume` without an unfinished run now
   expects the refusal, for a plan that has no run and for one whose run has ended. A new test there resumes a
   run whose process died before any stage. Another ends a result without a run: for a run that started no
   stage it gets no mark and the next run begins; for one with a started stage it is marked and the store
   refuses the next run. The test of a resumed recovery whose earlier run is gone now expects the mark.
3. On the JVM, 123 tests and 922 assertions in 32 namespaces pass, each test run twice: every test namespace of
   the etl base and of `projects/data-foundry/test/ai/miniforge/etl`, the qualification gates among them. Those
   gates end a run as partial and recover from it, so that status passes through `runs/end!` too. This PR
   changes no test of the base; the base's tests of the changed namespaces take 1 ms at most.
4. I broke the change in 19 places, one at a time, and ran seven namespaces on each. 18 fail a test. The one that
   fails none reads the pinned earlier run again when the context already has it. That is the same run, since
   `own!` refuses a resume that names another one. A control change of one docstring word fails none. For the
   changes of items 1.7 and 7, I broke the code in 12 more places and ran four namespaces on each: all 12 fail
   a test. I reshaped `own!` after that run; five breaks of the new shape, run on two namespaces, each fail a
   test. For the mark of item 1.6, three more breaks, run on two namespaces, each fail a test. A control change
   fails none in any run.
5. The changed comment forms of `execution` and `runner` were evaluated on the JVM. Each returns a failure and
   leaves no directory.
6. Not tested here: two processes at once. #3707 tests the refusal of a second owner at the store, and the gate
   for #2424 will run real processes.

## Deployment Plan

No configuration and no migration. The first run of a pack after this change finds no `.runs` directory and
begins a new run. Merge this PR and the next one back to back, so that the message of an unfinished run names
options the command has.

## Related Issues/PRs

Part of #2424 (tracker #2421). Base: `main`. #3707, the ownership of a run, #3713, the code pin, and #3719, the
request key, are merged. The options `--resume`, `--replace` and
`--runs-dir` of `etl run`, and the report's lines for a resumed or unfinished run, are the next PR.

## Checklist

- [x] A run that ends is recorded as ended, and the next run of the pack is a new one.
- [x] No network, credentials or private data.
