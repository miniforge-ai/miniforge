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
      nothing. A value with no uuid `:plan/run-id` is `:invalid-input`.
   2. `status` returns :pending, :executing, :completed, :failed or
      :cancelled.
   3. `await-result` returns the run's result as `execute-pipeline` returns
      it, or `:timeout` while the run goes on.
   4. `cancel` stops any further stage from starting, so the run ends
      :cancelled unless it ends first; a stage already running finishes.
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
   is refused too: there is no default.
5. Six new messages in `messages/en-US.edn`, and what each lets the user
   do:
   1. `:run/backend-unknown`: correct a backend name, given the names this
      runner has.
   2. `:run/plan-unidentified`: see that what was submitted is not an
      admitted plan.
   3. `:run/execution-unknown`: see that a run id was never submitted to
      this backend.
   4. `:run/execution-timeout`: know the run is still going, and await it
      again.
   5. `:run/execution-error`: see why a run stopped.
   6. `:run/execution-no-result`: see that a run ended on an error the
      backend could not report.
6. `interface.clj` holds the public API: `local-backend`,
   `recording-backend` and `select-backend`, and the operations as
   `submit`, `execution-status`, `await-result` and `cancel-execution`.
   The protocol namespace is for backends that implement it.
7. `pipeline-runner/deps.edn` declares `anomaly`, which it now requires
   directly.

## Testing Plan

1. `backend-test`, 7 tests and 46 assertions, run against a source whose
   extract blocks until the test releases it:
   1. A submitted plan completes its stages under the plan's stage ids. A
      second submit of the same plan returns the same id and binds
      nothing.
   2. While the first stage runs, status is :executing and a 50 ms await
      times out. A cancel then lets that stage finish, the second stage
      does not start, and the run ends :cancelled.
   3. An unknown run id is :not-found for status, await and cancel. A nil,
      an empty map and a string run id are :invalid-input on submit.
   4. A bind that returns a failure, throws, fails an assert, or throws an
      `Error` ends the run :failed with the matching message.
   5. Selection returns the named backend; an unknown kind and a nil kind
      are :unsupported, naming `[:local]`.
   6. A worker context whose `:cancelled?` answers true ends the run
      :cancelled; one holding nil is ignored and the run completes.
   7. The recording backend: the inner backend binds an equal plan that is
      not the identical object, so it was read back from JSON; the log
      holds submit, await-result and status in order; a plan with a
      changed run id is refused and never submitted.
2. Each of these changes fails a test:
   1. Starting a run on every submit.
   2. Ignoring the cancel flag, ignoring the caller's `:cancelled?` fn,
      or reading it with `get` and a default, which calls a nil fn.
   3. Falling back to another backend on an unknown kind.
   4. Dropping the run-id check.
   5. Dropping the AssertionError catch.
   6. Dropping the `finally`.
   7. Ignoring the await timeout.
   8. Status not reading a finished result.
   9. Passing the original plan to the inner backend.
   10. Passing a refused plan through.
3. The pipeline-runner and pipeline-plan tests pass under bb: 97 tests,
   508 assertions. With the ETL base tests, they pass on the JVM: 16
   namespaces, 126 tests, 681 assertions. The strata audit reports 0
   violations.

## Deployment Plan

None. Nothing calls the backends yet; the ETL runner moves to them in the
next PR.

## Related Issues/PRs

1. #2435: admission and stage execution (A6).
2. #2744, #2764, #2810: admission, plan binding, spawn decisions.
