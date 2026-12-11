<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-runner): the JobRunner port and its conformance suite

## Overview

This PR adds the job runner port for the hosted job API (#2508). A new `job-runner` component holds:

1. the `JobRunner` protocol, with five guarantees;
2. the port, which checks every launch and every adapter answer;
3. `check-adapter`, a conformance suite every adapter runs.

No adapter ships here. The suite is tested against a small fake runner in the test directory, and against seven broken
copies of it that the suite must fail. The next PR (A2, stacked on this one) adds the in-process runner and runs this
suite against it. PR B then wires the runner to the service's submit.

## Motivation

The boundary decision on #2508 (2026-12-10) names a job runner among the service's ports: "today the in-process runner
that `mf run` uses; #2510 adds the environment-backed worker runner". The service needs one port that both adapters
fill, and one suite that both pass. The suite is the port's contract, so it lands with the port.

## Layer

A port, in a new component. `job-runner` depends on `anomaly`, `job-contract` and `messages`. No existing brick
changes. The component joins the opt-in `job-service` project. Base branch: `main`.

## Changes in Detail

1. `interface.protocol`: `JobRunner`, with `start!` and `shutdown!`.
   1. `start!` only queues. A launch it refuses is never claimed or run. A launch whose run id is already queued or
      running is refused as `already-started`, even when the queue is full.
   2. A queued run calls `claim!` before any work, and runs only when the claim holds: it answers a value that is not
      nil, false or an anomaly, and does not throw.
   3. A claimed run calls `finish!` once, with `:completed`, `:failed` or `:cancelled`.
   4. The workflow runs under the launch's run id, with the launch's inputs.
   5. `shutdown!` refuses new launches, drops the queued ones unclaimed, waits a bounded time for the rest, and names
      both sets. It interrupts no run.
2. `schema`:
   1. `Launch`, closed: the run id, the workflow ref, the inputs (the contract's JSON object), and `claim!` and
      `finish!`.
   2. `Queued` and `Stopped`, the shapes of the runner's answers.
3. `port`: checks a launch before the adapter sees it and the answer after. A throw is `adapter-failed`; an Error
   propagates. An answer naming another run, or of the wrong shape, is `invalid-adapter-output`. This matches
   caller-identity's port.
4. `conformance` and `conformance-scenario`: twelve checks, run through the port.
5. `interface`: `start!`, `shutdown!` and `check-adapter`.
6. Six refusal messages in `config/job-runner/messages/system.edn`.
7. Workspace: the component's paths in `deps.edn`, and the `job-service` project's brick list and deps.

## Design Notes

1. **Owner.** A new `job-runner` component owns the port, the suite and, in A2, the in-process adapter. The adapter
   takes the workflow functions as arguments, so the component does not require `workflow`.
2. **Claim before work.** The caller's `claim!` is what makes a run start once.
   1. In PR B the claim appends `:execution :running` at the run's admission revision. A second claim of the same run
      loses on the revision.
   2. A claim holds only on a value that is not nil, false or an anomaly. A claim that throws does not hold.
3. **A started run is refused.** `start!` refuses a run id it already has queued or running. Without this, two
   copies of one launch would each call `claim!`, and only the claim's revision check would stop the second.
4. **Port faults.** When an adapter throws or answers out of shape, the port answers a fault without knowing whether
   the launch was queued. The claim keeps such a run from running twice; the protocol doc says so.
   1. The port passes an adapter's own anomaly through unchecked, as caller-identity's port does. An adapter may have
      faults the protocol does not list, such as a worker environment that is down.
   2. `interface.protocol` is public because adapters implement it. Callers go through `interface/start!` and
      `interface/shutdown!`, which call the port; PR B does.
5. **Shutdown interrupts nothing.** An interrupt in the middle of a phase would record a failure the workflow did not
   have. A run still going after the wait is named unfinished. It records its outcome when it ends, if the process
   is still running.
6. **A suite #2510 runs.**
   1. `check-adapter` takes a harness: `:build`, a function from a script to a new runner, plus `:concurrency` and
      `:capacity`. Capacity must be more than concurrency, and the runner's `shutdown!` must return within about a
      second.
   2. The script names workflows that complete, fail, cancel, throw, do not load, or block until a gate opens, and an
      `observe!` call each started workflow makes with its run id and inputs.
   3. Every check goes through the port and answers `{:check/id :check/passed? :check/expected :check/actual}`.
7. **No check races the runner's capacity**, for a runner whose `start!` counts its running and queued launches. A
   check either starts launches one at a time, each once the one before has logged its calls, or holds the runs it
   starts on a gate.
   1. The full-queue refusal is checked the second way: fill every thread and queue slot with runs blocked on the
      gate, start one more, then open the gate.
   2. The claim check sends unheld claims down both paths: three launches onto a free thread, one into the queue
      behind runs held on the gate.
   3. The capacity checks read the log after `shutdown!`, so a refused or duplicate launch the adapter ran late shows
      up either in the log or in `shutdown!`'s answer.
8. **The suite is tested.** `fake-runner` (test directory) runs one launch at a time on its own thread with one more
   queued, built on an atom rather than a thread pool. It passes every check. Seven broken copies each break one
   guarantee, and each fails the check for it: ignoring the claim, running on a nil or false claim, starting a run
   twice, an unbounded queue, keeping queued launches at shutdown, accepting starts after shutdown, and finishing a
   run twice.

## Known Limits

1. The check that a launch dropped or refused at shutdown is never claimed reads the log once, after the taken runs
   end. An adapter that claimed such a launch later still would pass it. The checks that `shutdown!` names the
   dropped launch and refuses later starts still apply.
2. An adapter that interrupts its runs after `shutdown!` returns, rather than during it, passes if the suite opens the
   gate first. The script asks that a blocking workflow fail when its wait is interrupted.
3. The harness's runner must, on `shutdown!`, wait long enough for a run that has recorded its outcome to end. Three
   checks shut down right after the last outcome is logged. A shutdown wait of zero would race them.
4. Five of the twelve checks have no broken fake showing that they fail: the run id answer, the run id and inputs a
   workflow sees, the taken runs left without an outcome or recording it later, and naming nothing at the end.
5. The suite's waits poll for up to ten seconds. A machine slower than that fails a check rather than hanging.

## Testing Plan

1. `port_test`:
   1. A valid launch reaches the adapter.
   2. Nine invalid launches are `invalid-input` and never reach the adapter: no run id, a string run id, an extra
      key, a keyword input key, a blank version, and a `claim!` or `finish!` that is missing or not a function.
   3. A throw is `adapter-failed`; an Error propagates. A start answer naming another run, none, or an extra key is
      `invalid-adapter-output`, and so are four shutdown answers of the wrong shape.
2. `conformance_test`: the fake passes all twelve checks; each of the seven broken copies fails the check for the
   guarantee it breaks.
3. Counts: 3 tests, 15 assertions in `job-runner` (`port_test` 2 and 7, `conformance_test` 1 and 8), all passing.
4. Mutants: `run_mutants_b1.py` (kept outside the repo) applied 18 mutants, one guard each, ran `port_test` and
   `conformance_test`, and restored each file byte-identically (checked by SHA-256). All 18 were caught. The suite's
   own checks are shown to fail by the seven broken fakes rather than by mutants.

| # | Mutant | File | Result |
|---|---|---|---|
| 1 | port: the launch is not checked | `ai/miniforge/job_runner/port.clj` | caught |
| 2 | port: an answer naming another run passes | `ai/miniforge/job_runner/port.clj` | caught |
| 3 | port: a start answer's shape is not checked | `ai/miniforge/job_runner/port.clj` | caught |
| 4 | port: a shutdown answer of any shape passes | `ai/miniforge/job_runner/port.clj` | caught |
| 5 | port: an adapter's throw is not caught | `ai/miniforge/job_runner/port.clj` | caught |
| 6 | port: an adapter's anomaly is checked as an answer | `ai/miniforge/job_runner/port.clj` | caught |
| 7 | caught?: an Error is caught | `ai/miniforge/job_runner/refusal.clj` | caught |
| 8 | Launch: other keys are accepted | `ai/miniforge/job_runner/schema.clj` | caught |
| 9 | Launch: any run id is accepted | `ai/miniforge/job_runner/schema.clj` | caught |
| 10 | Launch: any inputs are accepted | `ai/miniforge/job_runner/schema.clj` | caught |
| 11 | Launch: claim! may be left out | `ai/miniforge/job_runner/schema.clj` | caught |
| 12 | Launch: finish! may be anything | `ai/miniforge/job_runner/schema.clj` | caught |
| 13 | Queued: other keys are accepted | `ai/miniforge/job_runner/schema.clj` | caught |
| 14 | Stopped: other keys are accepted | `ai/miniforge/job_runner/schema.clj` | caught |
| 15 | Stopped: any ids are accepted | `ai/miniforge/job_runner/schema.clj` | caught |
| 16 | Launch: claim! may be anything | `ai/miniforge/job_runner/schema.clj` | caught |
| 17 | Launch: finish! may be left out | `ai/miniforge/job_runner/schema.clj` | caught |
| 18 | Stopped: unfinished may be anything | `ai/miniforge/job_runner/schema.clj` | caught |

## Size

`bb pr-budget`: 487 of 600 reportable lines. Four commits, each under 200: the port (194), the guarantee fixes and
port tests (67), the suite (174), and the fake runners with their tests (114).

## Deployment Plan

Nothing deploys. The component is reached only through the opt-in `job-service` project, and nothing calls it until
PR B.

## Follow-ups

1. A2, stacked on this one: the in-process runner and its settings, loaded from EDN. It runs every workflow in the
   server's process with no isolation between tenants. Its tests include this suite.
2. PR B: `job-store` keeps the submitted request; `job-service` gains the `:runner` port, starts a created run, claims
   it at the admission revision, and records its outcome.
3. Recovery PR: starts admitted runs that were never claimed, and settles `running` runs with no live runner.
   Controls, approve and accept come in the same PR.
4. #2510: its adapter runs `check-adapter`.

## Rules Review Notes

1. Anomalies are data at the interface (005). The port turns an adapter's throw into a fault.
2. Every new catch is slingshot `try+` (211), and none catches an Error.
3. Every refusal subtype has a catalog message (050). Each new file carries the Apache header (810).
4. Each namespace has at most three strata and ends with a REPL `(comment …)` block (210).
5. Poll intervals, waits and the fake's shape are named constants (006).
6. Tests are named `test-<behavior>` with "given … → …" descriptions. The only sleeps are inside condition polls,
   never a fixed wait.
7. No dead code (008): the interface exports nothing without a caller.
8. The interface namespace `ai.miniforge.job-runner.interface` is unique in the workspace (Polylith).

## Related Issues/PRs

1. Issue #2508: authenticated durable job API for consuming applications.
2. Issue #2510: the environment-backed worker runner, which runs this suite.
3. Builds on #2808 (job-store), #2821 (job service) and #2823 (workflow-scoped actions), all merged.

## Checklist

- [x] JobRunner port, conformance suite, fake runners, tests
- [x] Gate 1 and gate 2 reviews before the first push
- [ ] CI green, Copilot threads resolved, squash-merged
