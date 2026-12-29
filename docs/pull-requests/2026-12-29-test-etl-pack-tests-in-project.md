<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test(etl): the tests that run a whole pack move to the data-foundry project

## Layer

Tests of base `etl` only. No source file changes, and no test's body changes.

## Overview

35 tests of the base move from `bases/etl/test` to `projects/data-foundry/test`. Each runs a whole pack on local
files, or is in a file whose other tests do and reads, writes or looks for files itself. One test that touches no
file moves inside the base, from `runner-test` to `execution-test`.

## Motivation

Rule 310 places a test by its run time: under 100 ms in its brick, 100 ms or more in the project, and a test
with I/O usually in the project.

Part of #2424. The PR that makes `mf etl run` durable follows #3706 and #3707. In it, each run keeps a run store
on disk, with file syncs at every stage's start and end. Measured on that PR's draft, 18 of the base's tests took
100 ms or more in a run: 244 to 2060 ms in the first round. In the second round, the 16 that run a pack each time
took 126 to 735 ms; the other two read a result that the first round had computed. On main, with this change, two
of the 18 take that long in a round (186 and 135 ms).

The move comes first and alone, so that the durable-run PR holds only its own change.

## Changes in Detail

1. Four files move whole. Only the namespace's name changes; in `runner-integration-test`, one test and two
   requires leave as well (point 2).
   1. `cursors-test` becomes `cursors-integration-test` (9 tests).
   2. `outcomes-test` becomes `outcomes-integration-test` (5 tests).
   3. `runner-test` becomes `runner-integration-test` (10 tests).
   4. `qualification.preflight-runs-test` becomes `qualification.preflight-runs-integration-test` (6 tests).
2. `test-an-interrupted-wait-cancels-the-run-and-waits-for-its-result` stays in the base and moves from
   `runner-test` to `execution-test`. It tests `execution/await-draining` against a stub backend and touches no
   file.
3. `qualification.preflight-test` keeps `test-gate-is-registered`. Its run through the harness and its
   wrong-evidence test move, with their helpers, to the new `qualification.preflight-gate-integration-test`.
   `admitted-plan-test` and `admitted-plan-gate-integration-test` divide the admitted-plan gate's tests the same
   way.
4. `recover-test` keeps the two tests of a recovery that is refused before any stage runs. The two that run the
   pack and then recover move to `recover-integration-test`, which already holds two such tests.
5. `qualification.admitted-plan-probes-test` keeps five tests. `test-a-pack-runs-only-on-a-backend-there-is`
   moves to the new `qualification.admitted-plan-probes-integration-test`.
6. The files that moved whole keep their fast tests: four in the cursors file, one in the outcomes file and
   seven in the runner file. Each reads, writes or looks for files. Five of the six tests of the preflight runs
   read one observation of the gate's runs, which the first of them computes; the sixth writes a file.
   Splitting those files would have copied their helpers into two places.
7. Where the tests run changes with their place. `poly test` runs a brick's tests and no longer runs the moved
   ones. `bb test:integration` runs every `*_test.clj` under `projects/data-foundry/test`; in CI that is the
   `remaining` suite, on every pull request and on main.

## Testing Plan

1. The eleven namespaces touched, on the JVM, each test twice: 47 tests and 275 assertions, no failure. 37 of the
   tests are in the project (the 35 moved, and the two that `recover-integration-test` had); 10 are in the base.
2. Times in that run, on main with this change:
   1. The 10 tests in the base took 0 to 30 ms.
   2. The 37 in the project took 0 to 186 ms.
3. No test form changed. The top-level forms of every `*_test.clj` under `bases/etl/test` and
   `projects/data-foundry/test`, namespace forms aside, are the same 314 before and after; 117 of them are tests.
4. `clj-kondo` gives no warning on either test directory. `cljfmt` and the stratum lint pass on the eleven files.
5. `bb test:integration:plan` passes: the CI suites cover every project test.

## Deployment Plan

None. Tests only.

## Related Issues/PRs

Part of #2424 (tracker #2421). Base: `main`; it depends on no open PR. The durable-run PR will depend on this
one, on #3706 and on #3707.

## Checklist

- [x] No source file changes.
- [x] No test's body changes.
- [x] No network, credentials or private data.
