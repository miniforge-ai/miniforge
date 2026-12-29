<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(etl): `etl run` resumes or replaces an unfinished run

## Layer

Base `etl` (`etl.main`, `etl.report`, the message catalog) and base `cli` (`mf etl run`). It sits on the durable
run of the PR before it, which reads the context keys that these options set.

## Overview

`etl run` gets three options. `--resume` goes on with the run that a dead process left. `--replace` gives that
run up and begins another. `--runs-dir <dir>` names where runs are kept, in the place of `.runs` beside the
pipeline. The run's summary says how many stages a resumed run found ended, and tells a person how to go on with
a run that is not over.

## Motivation

Part of #2424. Since the PR before this one, a run whose process died is refused until its caller says whether
to resume or replace it, and the refusal's message names `--resume` and `--replace`. Only a caller of
`run-pack` could say either. This PR gives the command those options.

## Changes in Detail

1. `etl.main`, the JVM command.
   1. `run` reads `--resume` and `--replace` as flags and what follows `--runs-dir` as text (`run-coercions`). A
      flag takes no value, so one typed before the pipeline's path does not take the path. Text that reads as
      data, such as `false`, stays a directory's name.
   2. `run-context` turns the options into the run's context: `:runs/unfinished` is `:resume` or `:replace`,
      `:runs/directory` is the directory, and `:outcomes/recover` is the run after `--recover`, as before.
   3. `--resume` with `--replace` is refused with a message before the runner is called.
2. `etl.report/run-lines`, the run's summary.
   1. A resumed run has one more line, which says how many stages had ended before.
   2. A run that is not over ends with how to go on: `--resume`, or `--resume --recover <run>` when the run
      goes on from an earlier run. Its plan was admitted under that earlier run's key and is found under it.
   3. Such a run has no line that says to recover it. While it is unfinished, a run that goes on from it is
      refused like any other run of the pack.
3. `mf etl run` (base `cli`) hands the three options on to the JVM command as typed, and its usage names them.
4. The catalog gets four messages: the resumed line, the two hints and the refusal of both flags. The usage and
   help lines of `etl run` name the options.

## Testing Plan

1. `main-options-test` (base `etl`, three tests, 15 assertions): each option reaches the runner as the run's
   context; `false` after `--runs-dir` stays a directory's name; a flag typed before the pipeline's path leaves
   the path as the pipeline; `--resume` with `--replace`, and `--runs-dir` without a value, are refused before
   the runner is called.
2. `report-test` (two new tests): the last line of a run that is not over says to resume it, names the earlier
   run when it goes on from one, and no line says to recover it; a resumed run has one more line, with the count.
3. `etl-run-test` (base `cli`, one new test, 7 assertions): `mf etl run` hands each option on as typed, and a flag
   typed before the pack leaves the pack as the pack.
4. `durable-run-integration-test` (project, three new tests, 13 assertions) runs the command itself, through
   `etl.main/-main`, on the fixtures' pack after a process that died: without an option it fails and runs no
   stage; with `--resume` it exits 0, runs no stage again and prints the resumed line; with `--replace` it runs
   every stage again; with `--runs-dir` the run is kept in the directory named.
5. On the JVM, 25 tests and 108 assertions in six namespaces pass, each run twice. The unit tests take 2 ms at
   most, so they are in their bases. The three command tests took 417 to 659 ms, so they are in the project.
6. Mutations: I broke the change in 22 places, one at a time. All 22 fail a unit test. Seven of them, run against the three
   command tests alone, each fail one of those too. A control change of one docstring word fails none.
7. Not tested: the two commands as separate processes. `mf etl run` is tested up to the argument list it hands
   the JVM command, and the JVM command from `-main` on.

## Deployment Plan

None. Merge it right after the PR before it.

## Related Issues/PRs

Part of #2424 (tracker #2421). Base: `feat/etl-durable-wiring`, the durable run of the etl base, which this PR
depends on; `main` once that has merged.

## Checklist

- [x] A run without the new options is run as before.
- [x] No network, credentials or private data.
