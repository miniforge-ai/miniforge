<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(pipeline-runner): execution backends that run admitted plans

## Layer

Application (pipeline-runner component). The ETL base selecting a backend
after admission is the next PR.

## Depends on

1. #2744 (admission, merged), #2764 (plan binding, merged) and #2810
   (spawn decisions, merged).

## Overview

A pipeline can now be submitted to an execution backend as an admitted
plan. The new `ExecutionBackend` protocol has four operations: submit,
status, await-result and cancel. Two backends implement it: a local backend
that runs plans in this process, and a recording backend that logs every
operation on another backend. Backend selection names a backend by kind
and refuses a kind it does not know. `execute-pipeline` is unchanged and
stays synchronous.

## Motivation

Issue #2435 asks for asynchronous submit, status, await and cancel operations,
so that a durable backend can run the same plans later, and for backend
selection that never falls back to local execution. Only the plan crosses
to a backend. The backend binds it on its own side to rule fns,
connectors and transforms, as a worker in another process would bind a
plan it decoded.

## Changes in Detail

1. `pipeline-runner.interface.backend` defines the `ExecutionBackend`
   protocol. Every operation returns data, and an operation the backend
   cannot do is an anomaly:
   1. `submit` takes an admitted plan and returns `{:execution/id <the
      plan's run id>}`. A plan whose run id the backend already has starts
      nothing. A value that is not an admitted plan, as `pipeline-plan`'s
      encode checks one, is `:invalid-input`, and nothing runs. That
      includes a plan altered after admission with its ids and hashes
      kept.
   2. `status` returns :pending, :executing, :completed, :failed or
      :cancelled.
   3. `await-result` returns the run's result as `execute-pipeline` returns
      it, with `:execution/id` set to the run's id, or `:timeout` while the
      run goes on. `execute-pipeline` gives its pipeline run an id of its
      own, so `:execution/id` is the one status and await take. A timeout
      that is not a whole number of milliseconds, 0 or more, that fits a
      long is `:invalid-input`. An interrupted wait is `:unavailable`: the
      waiting thread's interrupt flag is set again, and the run goes on.
   4. `cancel` stops any further stage from starting, and a stage already
      running finishes, as with `execute-pipeline`'s `:cancelled?` fn. The
      run ends :cancelled when a stage was left unstarted. A cancel during
      its last stages lets it end :completed, since those stages' effects
      happened; reporting :cancelled would also keep an incremental
      pipeline's cursor from advancing past data it published.
   5. An unknown run id is `:not-found` for status, await and cancel.
2. `local-backend` takes a worker, `{:bind :connectors :context}`. On
   submit it starts a thread that binds the plan and runs the bound
   pipeline with `execute-pipeline`. The context's `:cancelled?` fn also
   answers true once the run is cancelled. A bind that fails becomes the
   run's result. A bind or run that throws an Exception or a failed assert
   ends the run :failed with the error's message. Any other error still
   leaves a result, "ended without a result", so no caller waits forever.
   Runs are kept in memory and do not survive the process.
3. `recording-backend` wraps another backend and appends each operation,
   and what it returned, to a vector in an atom the caller owns. It sends
   each submitted plan through `pipeline-plan`'s JSON encode and decode, so
   the inner backend gets the plan as a remote worker would decode it. A
   plan that does not cross, such as one altered after admission, is
   refused with the encode or decode anomaly and never reaches the inner
   backend.
4. `select-backend` returns the backend registered under a kind, or an
   `:unsupported` anomaly whose data names the kinds there are. A nil kind
   is refused too, even when the map has a nil key: there is no default.
5. Seven new messages in `messages/en-US.edn`, and what each lets the user
   do:
   1. `:run/backend-unknown`: correct a backend name, given the names this
      runner has.
   2. `:run/execution-unknown`: see that a run id was never submitted to
      this backend.
   3. `:run/execution-timeout`: know the run is still going, and await it
      again.
   4. `:run/execution-error`: see why a run stopped.
   5. `:run/execution-no-result`: see that a run ended on an error the
      backend could not report.
   6. `:run/timeout-invalid`: correct an await timeout, given the value
      that was refused.
   7. `:run/await-interrupted`: know the wait stopped but the run did
      not, and await it again.
6. `interface.clj` holds the public API: `local-backend`,
   `recording-backend` and `select-backend`, and the operations as
   `submit`, `execution-status`, `await-result` and `cancel-execution`.
   The protocol namespace is for backends that implement it.
7. `pipeline-runner/deps.edn` declares `anomaly`, which it now requires
   directly. A submit refused as not admitted carries `pipeline-plan`'s
   own refusal message.

## Testing Plan

1. `backend-test`, 10 tests and 75 assertions, run against a source whose
   extract blocks until the test releases it:
   1. A submitted plan completes its stages under the plan's stage ids. A
      second submit while the first run is held at its gated stage returns
      the same id, binds nothing, and leaves one live thread named for the
      run, checked as soon as submit returns, with no wait. The result's `:execution/id` is the plan's run id, and
      status takes it.
   2. While the first stage runs, status is :executing and a 50 ms await
      times out. A cancel then lets that stage finish, the second stage
      does not start, and the run ends :cancelled. A cancel while the
      only stage of a one-stage plan runs lets it finish, and the run ends
      :completed.
   3. An unknown run id is :not-found for status, await and cancel. A nil,
      an empty map, a string run id and a plan whose stage config changed
      after admission are :invalid-input on submit, and nothing is bound.
      A nil, string, negative, fractional or too-large timeout is
      :invalid-input; an int or a bigint one waits. Interrupting a thread
      that awaits a running run through the recording backend returns
      :unavailable, leaves the thread's interrupt flag set, logs the call,
      and the run still completes.
   4. A bind that returns a failure, throws, fails an assert, or throws an
      `Error` ends the run :failed with the matching message and the run's
      `:execution/id`.
   5. Selection returns the named backend; an unknown kind and a nil kind
      are :unsupported, naming `[:local]`, and so is a nil kind when a
      backend is registered under a nil key.
   6. A worker context whose `:cancelled?` answers true ends the run
      :cancelled; one holding nil is ignored and the run completes. A
      cancel acknowledged while the caller's `:cancelled?` fn is still
      running, which then answers false, still stops the first stage
      from starting.
   7. The recording backend: the inner backend binds an equal plan that is
      not the identical object, so it was read back from JSON; the log
      holds submit, await-result and status in order; a plan with a
      changed run id is refused and never submitted.
2. Each of these changes fails a test:
   1. Starting a run on every submit.
   2. Ignoring the cancel flag, ignoring the caller's `:cancelled?` fn,
      or reading it with `get` and a default, which calls a nil fn.
   3. Falling back to another backend on an unknown kind.
   4. Checking only for a uuid run id instead of encoding the plan.
   5. Dropping the AssertionError catch.
   6. Dropping the `finally`.
   7. Ignoring the await timeout.
   8. Status not reading a finished result.
   9. Passing the original plan to the inner backend.
   10. Passing a refused plan through.
   11. Looking up a nil kind.
   12. Leaving `:execution/id` off a completed or a failed bind's result.
   13. Not checking the timeout, or allowing a negative one.
   14. Not catching the interrupt, or not setting the flag again.
   15. Not reading the cancel flag again after the caller's fn returns.
3. The pipeline-runner and pipeline-plan tests pass under bb: 100 tests,
   537 assertions. With the ETL base tests, they pass on the JVM: 16
   namespaces, 129 tests, 710 assertions. The strata audit reports 0
   violations.
4. Each backend test runs in under 100 ms, the component-test limit in
   the polylith standard: under 10 ms each, and about 60 ms for the one
   that waits out a 50 ms await. Waits are bounded by named constants.

## Deployment Plan

None. Nothing calls the backends yet; the ETL runner moves to them in the
next PR.

## Related Issues/PRs

1. #2435: admission and stage execution (A6).
2. #2744, #2764, #2810: admission, plan binding, spawn decisions.
