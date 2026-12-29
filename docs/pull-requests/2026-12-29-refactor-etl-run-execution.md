<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(etl): the runner's inputs and execution get namespaces of their own

## Layer

Base `etl`: two new namespaces, `etl.inputs` and `etl.execution`, cut from `etl.runner`. `etl.main` reads the run
configuration from its new place. One message moves into the base's catalog.

## Overview

`etl.runner` read a pack's two files, built its connectors, admitted and bound the pipeline, ran the plan on a
backend, and wrote the run's record outcomes and cursors: 330 lines. This PR moves the reading to `etl.inputs` and
the running to `etl.execution`. `etl.runner` keeps admission, `run-pack`, `validate-pack` and `list-pipelines`, in
177 lines. The functions move with their bodies as they were, but for the four changes listed below.

## Motivation

Part of #2424. The next PR has `etl run` keep a journal of its run in the run store, which adds to the execution
half and to `run-pack`. Splitting first keeps that PR to its own change, and keeps each file within three layers.

## Changes in Detail

1. `etl.inputs`:
   1. `load-inputs` reads the pipeline and the environment, once each, and refuses an environment that names a
      connector type the runner lacks. On `main` the read was a private `load-inputs`, and `run-pack`,
      `validate-pack` and `load-run-configuration` each made the connector-type check after it. The read is now
      the private `read-inputs`, and the check is made in one place.
   2. `load-run-configuration` moves as it was, but for the check that `load-inputs` now makes for it.
   3. `instantiate` moves and is now public, for `etl.runner`. It binds its resolution context above the map it
      returns, and that context has one entry less: see change 4.3.
2. `etl.execution`:
   1. `await-draining`, `persist-uninterrupted`, `keep-run!` and `run-on-backend` move as they were.
   2. `refused` moves and is now public, for `etl.runner`.
   3. `execute!` is new. It is the end of `run-pack`: run the admitted plan on the backend, then write the run's
      record outcomes and cursors.
3. `etl.runner` calls the two namespaces. `run-pack`, `validate-pack` and `list-pipelines` keep their names,
   arguments and docstrings. `load-run-configuration` was public there too; `etl.main` is its only caller. The
   namespace docstring is cut to five lines.
4. Four changes that are not moves:
   1. The order of two refusals in `run-pack`. On `main` an earlier run that cannot be recovered was reported
      before an unsupported connector type. Now the connector type is reported first, since `load-inputs` checks
      it. The two differ only for a run that has both faults. Either way the run fails before any stage runs.
   2. The message for an unsupported connector type was built in the code. It is now the catalog's
      `:run/connector-types-unsupported`, with the same text.
   3. `instantiate` no longer puts the environment's stage overrides into the resolution context under
      `:stage-configs`. `pc/bind-plan` replaces that entry with the overrides of the environment it is given, so
      the value was never read.
   4. `execute!` hands the backend and `keep-run!` the context after the cursors are primed and the built-in
      transforms added. `run-pack` handed them the context from before that. They read three of its keys,
      `:execution/backend`, `:request/key` and `:logger`, and neither step changes those.

## Testing Plan

1. `inputs-test`, new, three tests:
   1. A pipeline file or an environment file that is not there fails with its reader's own error, for the inputs
      and for the run configuration.
   2. An environment with a placeholder is kept as written and resolved, and the run configuration has the
      resolved one.
   3. An environment that names an unknown connector type is refused, with the catalog's message.
2. `execution-test`, new, one test: a run whose backend refuses the plan, or answers the wait with an anomaly,
   fails with that anomaly and its message. A refused plan is not waited for.
3. `runner-test` gains one test and one assertion:
   1. A pipeline that is not there fails validation and the run with the loader's error.
   2. A pipeline that admission refuses fails the run with the same error as validation.
4. `recover-test` gains one test: an unknown connector type is reported before an earlier run that left no file.
   This pins change 4.1.
5. `cursors-test` gains one test: the logger in the run's context reaches the cursor store for the read and for
   the write.
6. The two tests of `await-draining` and `persist-uninterrupted` stay in `runner-test` and call the functions in
   their new namespace.
7. The base's tests and the project's three etl integration tests pass on the JVM: 77 tests, 506 assertions. The
   new tests take 0 to 27 ms each, so they are in `bases/etl/test`.
8. I broke the moved and new code one place at a time and ran those tests on each. Of the first 46 places, 17
   went unnoticed: the moved code had branches that no test reached. The tests above are for those. One more
   place, a refusal without its message, went unnoticed after that, and `execution-test` now compares the message.
   All 49 places fail a test.

## Deployment Plan

None. `mf etl` behaves as before, but for the order in change 4.1.

## Related Issues/PRs

Part of #2424 (tracker #2421). Base: `main`. The journal PRs of the runner, #3692 and #3694, do not touch this
base.

## Checklist

- [x] `run-pack`, `validate-pack` and `list-pipelines` keep their names, arguments and docstrings.
- [x] No network, credentials or private data.
