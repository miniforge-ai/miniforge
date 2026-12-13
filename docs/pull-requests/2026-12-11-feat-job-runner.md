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

No adapter ships here. The suite is tested against a small fake runner in the test directory, a copy of it that takes
queued launches newest first, and nine broken copies that the suite must fail. The next PR (A2, stacked on this one)
adds the in-process runner and runs this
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
   propagates, and so does an InterruptedException, after the port sets the thread's interrupt flag again. An answer
   naming another run, or of the wrong shape, is `invalid-adapter-output`. This matches caller-identity's port.
4. `refusal/on-throw`: what a `try+` `(catch Object _ …)` clause answers. It decides on `:throwable`, the object
   thrown, because slingshot's `:object` is an ex-info's data whenever an ex-info is anywhere in the cause chain.
5. `conformance` and `conformance-scenario`: thirteen checks, run through the port.
6. `interface`: `start!`, `shutdown!` and `check-adapter`.
7. Six refusal messages in `config/job-runner/messages/system.edn`.
8. Workspace: the component's paths in `deps.edn`, and the `job-service` project's brick list and deps.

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
   4. Nothing in the suite sleeps. A check waiting for the runner watches the call log atom: `within` checks its
      predicate once, then on each change to the atom, and delivers a promise when it holds; the wait is a `deref` of
      that promise bounded by `patience-ms`, ten seconds. The fake runner's `shutdown!` waits on its state atom the
      same way. One wait does run its whole length: in the shutdown checks the taken runs are held until `shutdown!`
      returns, so the runner's own shutdown wait, about a second for the fake, elapses.
7. **A `start!` that does not answer fails a check.** Each `start!` runs in a future that the suite derefs with its
   patience. One that has not answered ends its group of checks, and `:start/answers-at-once` names the groups it
   left waiting. When each group ends, `check-adapter` delivers its gate, so no blocked workflow is left behind. A
   runner that runs workflows inside `start!`, or waits there for queue room, fails rather than hangs the suite.
8. **No check depends on scheduling.** A check starts launches one at a time, each once the one before has logged its
   claim or its outcome, or holds the runs it starts on a gate. So the check decides which launches are taken and
   which wait, whatever order the runner takes queued launches in, and no start races the capacity of a runner whose
   `start!` counts its running and queued launches.
   1. The capacity check waits for each worker to claim its blocked run before it fills the queue. It retries a
      running ID with space available, then a running ID and a known queued ID at capacity.
   2. The claim check sends unheld claims down both paths: three launches onto a free thread, one into the queue
      behind runs held on the gate. The held runs start one at a time, each once the one before has claimed. Once
      all have, they hold every thread, so no earlier launch still counts against capacity when the queued one
      starts.
   3. The shutdown check starts the taken runs the same way and only then the queued one, so the queued one is the
      launch `shutdown!` drops.
   4. The capacity checks read the log after `shutdown!`, so a refused or duplicate launch the adapter ran late shows
      up either in the log or in `shutdown!`'s answer.
9. **The suite is tested.** `fake-runner` (test directory) runs one launch at a time on its own thread with the rest of
   its capacity queued, built on an atom rather than a thread pool. It passes every check, and so does a copy that
   takes queued launches newest first. Nine broken copies each break one guarantee, and each fails the check for it:
   ignoring the claim, running on a nil or false claim, starting a run twice, an unbounded queue, keeping queued
   launches at shutdown, accepting starts after shutdown, finishing a run twice, running workflows inside `start!`,
   and waiting in `start!` for queue room.

## Known Limits

1. The check that a launch dropped or refused at shutdown is never claimed reads the log once, after the taken runs
   end. An adapter that claimed such a launch later still would pass it. The checks that `shutdown!` names the
   dropped launch and refuses later starts still apply. The watch reads the log as soon as the last outcome is
   logged, so such an adapter now passes more often than it did under polling. Closing this needs a second
   `shutdown!`, whose behavior the protocol does not define yet.
2. An adapter that interrupts its runs after `shutdown!` returns, rather than during it, passes if the suite opens the
   gate first. The script asks that a blocking workflow fail when its wait is interrupted.
3. The harness's runner must, on `shutdown!`, wait long enough for a run that has recorded its outcome to end. Three
   checks shut down right after the last outcome is logged. A shutdown wait of zero would race them. With the fake's
   one-second wait, a pause of over a second between a run's last callback and the fake clearing it fails a check: a
   false failure, never a false pass.
4. Five of the thirteen checks have no broken fake showing that they fail: the run id answer, the run id and inputs a
   workflow sees, the taken runs left without an outcome or recording it later, and naming nothing at the end.
5. A check waits at most ten seconds for the runner to reach a state, and a `start!` at most ten seconds to answer. A
   machine slower than that fails the check rather than hanging.
6. No test fails if `claim-checks` or `shutdown-checks` goes back to starting its launches together; the two mutants
   for this are listed below as not caught. A conforming runner may claim a launch at any moment, so the old order
   fails only on some schedules: a held run refused while an earlier launch still counts against capacity, or a
   queued launch taken before the one the check meant to be taken. No fake can force those schedules without
   depending on timing. What covers the two checks instead: the code starts each held or taken run only after the
   previous one's claim is logged, and starts the queued launch only after that; and the fake that takes the newest
   queued launch first passes every check.
7. Ordinary `shutdown!` checks call the adapter directly to measure its documented behavior. A shutdown
   during timeout cleanup has a deadline, and the harness cancels timed-out calls.

## Testing Plan

1. `port_test`:
   1. A valid launch reaches the adapter.
   2. Nine invalid launches are `invalid-input` and never reach the adapter: no run id, a string run id, an extra
      key, a keyword input key, a blank version, and a `claim!` or `finish!` that is missing or not a function.
   3. A throw is `adapter-failed`; an Error propagates. A start answer naming another run, none, or an extra key is
      `invalid-adapter-output`, and so are four shutdown answers of the wrong shape.
   4. An interrupted `start!` propagates its InterruptedException, and the thread's interrupt flag is set afterwards,
      including for an interrupt with an ex-info cause. The test reads the flag before any assertion, because
      clojure.test's report counter runs an STM transaction that clears a pending interrupt.
2. `conformance_integration_test` in the `job-service` project:
   1. The fake and its LIFO copy pass all thirteen checks. Each of the nine broken copies fails the check for the
      guarantee it breaks, the two that hang `start!` within the suite's patience.
   2. Once `check-adapter` returns, every gate the suite made has been delivered, so no workflow is left blocked.
3. `conformance_scenario_test` in the component checks that `within` answers true when its predicate already holds,
   true when only a later change makes it hold, and false when it never holds, and leaves no watch on the atom.
4. The suite passed 6 tests and 23 assertions. The new checks catch an adapter that loses a middle launch or
   accepts duplicates while room remains, and verify that aborted scenarios interrupt starts and close each runner.
5. Before the integration test move, `run_mutants_b1.py` (kept outside the repo) applied 18 mutants, one guard each, ran
  `port_test` and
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

`bb pr-budget`: 592 of 600 reportable lines.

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

1. Anomalies are data at the interface (005). The port turns an adapter's throw into a fault, except an Error or an
   interrupt.
2. Every new catch is slingshot `try+` (211). Each catches `Object` and answers through `refusal/on-throw`, which
   rethrows an Error, and an InterruptedException after setting the interrupt flag again, as `config/resource` does.
3. Every refusal subtype has a catalog message (050). Each new file carries the Apache header (810).
4. Each namespace has at most three strata and ends with a REPL `(comment …)` block (210).
5. The suite's patience, the fake's shutdown wait and the fake's shape are named constants (006).
6. Tests are named `test-<behavior>` with "given … → …" descriptions. Nothing sleeps (testing standards): every wait
   is a watch on an atom and a bounded `deref`.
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
