<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent-environment): judge readiness through the controller

## Overview

For issue #2511, PR 2 of 5: the controller runs the readiness judge. A provider now supplies two more
things behind a port: one read of an environment's state, and a way to run one declared check. The
controller's new `judge!` reads the leased environment's state, runs every check the requester
declared, and hands both to the classifier from #2752, which returns the verdict and its exit code.
A snapshot that is not ready is taken again after a pause, within bounds set in EDN config.

API surface class 1: in-process EDN. The fake provider implements the port; the Kubernetes provider
does in PR 3.

## Layer

Domain and adapter: `agent-environment` (controller, fake provider, conformance suite) gains a
dependency on `agent-environment-readiness`. Both are opt-in, in the `agent-environments` project
only. Base branch: `main`.

## Motivation

PR #2752 defined what ready means and how one snapshot is classified, but nothing ran a check or
read an environment. The judge has to run inside the controller: the checks run commands and images in
the run's environment, so they need the same lease, ledger record and live grant as `exec!`, and
the verdict must name the environment the lease names, not one the provider was pointed at by
mistake.

## Changes in Detail

1. `interface/protocol`: a second protocol, `ReadinessProvider`, beside `EnvironmentProvider`:
   1. `observe-state`: one read of the environment as an `ObservedState` from #2752, ended within a
      given number of milliseconds; past them the provider stops and returns `observe-timeout`;
   2. `run-check!`: run one declared check for at most a given number of milliseconds and return its
      check result, or an anomaly marked as for `exec!` when its end was unseen.

   Both refuse a target whose UID is not the environment's. Neither throws on an interrupt: each returns
   an anomaly (`observe-interrupted`, or `check-interrupted` marked as an unseen end) with the thread's
   interrupt flag set again, so the judge's admission and receipt settle as for any provider anomaly.
   `leased`, where every leased call settles, writes the settlement and receipt on a thread of its own
   and waits for it (`support/uninterruptible`). The file and journal ledgers write through
   `FileChannel`, which closes when its thread is interrupted. An interrupt aimed at the calling thread,
   the one the call returned with (a provider's answer or a retry's pause cut short) or one that lands
   meanwhile, is kept and set again once both are written. Clearing the flag on the calling thread is
   not enough: JDK 21's `Thread.interrupt` sets the flag first and closes the target's open channel
   after. A thread that consumed the interrupt and went on to its settlement write can have that
   write's channel closed by the same, slower `interrupt` call. Linux CI hit this on d01e664bf: the
   journal ledger lost an interrupted check's unseen mark. It reproduced on macOS under CPU load as
   `ClosedByInterruptException` in the write's `force`, with the flag clear before and after. This also
   fixes exec, whose Kubernetes boundary answers `kubectl-interrupted` with the flag set and settled the
   same way on main. A provider that throws anyway, breaking its promise, has its call settled and
   receipted too: `leased` turns the throw into `provider-threw` (`:fault`), or an
   `InterruptedException` into `provider-interrupted` (`:unavailable`) with the flag set again. Both
   are marked as an unseen end, since a throw says nothing of whether the call reached the environment.
   Before, a throw left the admission in flight and wrote no receipt.
   The boundary is the provider's, as for `exec!`; the Kubernetes provider's kubectl boundary already
   turns an interrupt into `kubectl-interrupted` this way. A separate protocol leaves the Kubernetes
   provider working unchanged until it implements the port in PR 3.
2. `fake`: the fake implements the port. It reads an environment as empty and ready, unless
   `:fake/observed-fn` maps that read to another. An HTTP or TCP check reaches only a Service the read
   lists with a ready endpoint on the check's port; a command or image check runs its argv through the
   exec function. `fake/checks` lists the checks run in a namespace. A read takes `:fake/observe-ms`,
   spent through `:fake/wait!` (default: the thread sleeps), and stops at its budget when longer. A
   check counts itself in flight while it runs, as an exec does, so a cancel meanwhile is unconfirmed.
   Unless `:fake/exec-fn` is given, a command check runs `sleep N` by spending N seconds through
   `:fake/wait!`, so an interrupt can land mid-check. Past the check's budget it spends only the budget
   and the check times out; a duration that is not a whole number of seconds, zero or more, exits 1 at
   once. An exec never waits.
3. `judge_settings` and `resources/config/agent-environment/judge.edn`: the judge's bounds as config
   (rule 007): `:judge/max-timeout-seconds` 900, `:judge/max-attempts` 60,
   `:judge/retry-interval-seconds` 15. A controller's `:judge` option overrides any of them;
   `create-controller` checks the merged map against a closed schema, so a value that is not a
   positive integer, or an unknown key, is invalid input naming the key.
4. `controller`: a `:sleep!` option, the wait between snapshots (default: `pause`, which sleeps the
   calling thread and returns false when interrupted, with the interrupt flag set again).
5. `lifecycle/judge` and `interface/judge!`: `(judge! controller acting lease declaration
   command-exit-code)` returns the Verdict, or a refusal or failure anomaly. Each snapshot:
   1. reads the state within what is left before the deadline; one naming another environment UID
      is refused, `uid-mismatch`, and one with the environment's UID under a namespace other than the
      lease's fails, `namespace-mismatch` (a fault: endpoints are built from that namespace), both
      before any check runs. The cluster domain and Service names have nothing in the lease to compare
      with: the domain is the provider's cluster configuration, the Services the environment's own;
   2. runs the checks in order, each for its own timeout or what is left before the deadline (the
      declaration's timeout, capped by `:judge/max-timeout-seconds`). A check not started by then
      has no result, which the classifier reads as `readiness-timeout`;
   3. classifies the state and results with the exit code.

   A provider anomaly ends the call. A requester's command that exited other than 0 fails every
   snapshot, so the first snapshot's verdict is returned. Otherwise a snapshot that is not ready is
   taken again after the retry interval while an attempt is left and more time than the interval
   remains. After each pause the entry, lease, state and principal are checked, then the live grant,
   then the entry again, since the grant lookup can block: a cancel or a revoked grant during the
   wait or the lookup ends the call with its refusal. A pause cut short, or a lookup that outlasts
   the deadline, returns the verdict so far; nothing is read with no time left. Seconds become
   milliseconds only after they are clamped to the time left or the cap, so no value overflows.
6. Wiring: `:environment/judge` joins the receipt operations, is admitted only while provisioned,
   records its admission in the ledger, and needs the acquire's grant to still authorize it, as exec
   does. A provider without the port is refused, `readiness-unsupported`, before any ledger change.
   The receipt carries the verdict's reason.
7. `conformance/run-readiness` and `interface/run-readiness-conformance`: the port's suite, with
   `run-conformance`'s options and result shape, plus `:checks-run`, `(checks-run provider namespace)`:
   the checks a provider has run in a namespace (`fake/checks` for the fake), and `:clock-ms`, the clock
   the bounded read and check are timed on (the JVM's monotonic clock unless given). A check whose setup
   fails fails; none passes on zero evidence:
   1. `judge-reads-state-and-runs-checks`: a ready environment is judged ready by a command check,
      and not ready, `check-failed`, by a TCP check on a Service it does not have. Each judge call must
      return on its own within the declaration's timeout (60 s) and the slack;
   2. `readiness-port-refuses-another-uid`: both port operations refuse a target with another UID, and
      one missing its UID or namespace or holding keywords for them, and `checks-run` counts no check
      run in the environment's namespace meanwhile. A refusal marked as one that may still run does not
      count. Then the environment's own target reads as a valid `ObservedState` and its check is
      counted and exits 0, which proves the count sees runs; without `:checks-run`, or with one that
      sees none, the check fails, as it does for a failed acquire or a port that refuses every target.
      Each call must return on its own within its 30 s budget and the slack;
   3. `readiness-observe-bounded`: a read of the acquired environment given 100 ms returns on its own
      within it and one second's slack, on `:clock-ms`; a failed acquire fails the check;
   4. `readiness-check-bounded`: a `sleep 20` command check given 100 ms returns on its own within it
      and the slack, on `:clock-ms`, with its timed-out result. A check that ends any other way, or
      that the suite had to interrupt, fails, as does a failed acquire;
   5. `readiness-interrupt-unseen`: a `sleep 20` command check is interrupted once `:checks-run` shows
      it started, waiting up to the 30 s budget the check is given, so a port that takes time to
      resolve or fence its target is not interrupted before it starts. It returns within
      5 s as the port promises: `check-interrupted`, marked as an end that was not seen, with the
      interrupt flag set. A report that it stopped, another anomaly, a cleared flag, a throw or no
      answer fails. So does an interrupt that proves nothing in flight: the environment must have been
      acquired with its UID, `:checks-run` must show the check started, and no answer may have come
      before the interrupt;
   6. receipts valid and unqualified, and cleanup confirmed, as in `run`.

   The suite bounds each port and judge call it makes on wall-clock time, at the budget it gave the
   call plus the slack. `fixtures/within` runs the call on a daemon thread and reports how it ended:
   returned on its own, threw, or still running at the bound. A call still running is interrupted, and
   it fails its check whatever it returns after (`fixtures/on-time`): the controller sends no interrupt
   in production, so a port that only stops when interrupted would run past every limit there. The
   interrupt check is the exception, since there the suite's interrupt is the point. Each readiness
   check also runs within `fixtures/check-answer-ms` (10 minutes), which covers its setup, and its
   cleanup within `fixtures/cleanup-budget-ms` (60 s) and the slack, since the port declares no cleanup
   budget. A check whose cleanup has not answered by then, a deprovision or confirm-gone read that never
   returns, fails with `:cleanup/no-answer-ms` and counts as unconfirmed. So a port that never returns
   fails the suite instead of holding it.

## Design Notes

One operation, `judge!`, rather than separate check and observe operations on the controller: nothing
calls either alone, and a verdict needs both under one admission, one deadline and one UID check.
The port keeps them as two provider calls, so a provider reads the cluster once per snapshot and runs
each check on its own timeout.

The port is a second protocol rather than two more methods on `EnvironmentProvider`. The Kubernetes
provider keeps compiling and passing `run-conformance` unchanged; `judge!` refuses a provider without
the port. `run-readiness` is a separate suite for the same reason: the cluster conformance test
requires every `run-conformance` check to pass, so it joins that test when the Kubernetes provider
implements the port in PR 3.

A read that cannot finish within its budget is an `observe-timeout` anomaly of type `:timeout`,
receipted failed, with the admission cleared. It is not a `readiness-timeout` verdict: the classifier
needs an `ObservedState` to give any verdict, and `readiness-timeout` names a declared check that did
not finish, which blames the consuming application for what is the provider's failure to read. It
is not marked as an unseen end either: a read changes nothing in the environment, so nothing can
still be running there.

The judge reads the state before it runs any check, and compares the state's environment UID with the
lease's. A provider that answered for a recreated namespace is refused before a check reaches it.

The deadline is per call, not per snapshot: the declaration's timeout is how long the requester will
wait for ready. `:judge/max-timeout-seconds` caps it so one call cannot hold its admission
indefinitely. A check runs for the smaller of its own timeout and what is left, and a check that would
start after the deadline does not run, so its missing result decides `readiness-timeout`.

The judge retries a verdict that is not ready, as #2752 left that choice to the caller, with one
exception that follows from the inputs. The requester's command exit is fixed for the call, and the
classifier fails every snapshot when it is neither nil nor 0, so the judge takes one snapshot then.
It checks the exit code, not the verdict's reason: `command-failed` comes last in precedence, so
another reason, such as `dependency-unready`, may decide that verdict. Other reasons that will not
change on their own, such as `job-failed`, are still retried; see the open questions below.

The receipt's reason is the verdict's reason, such as `:reason/check-failed`, on an applied receipt:
the judge ran, and the verdict is its result. Refusals and provider failures are receipted refused or
failed as for any leased call.

The controller trusts the port's timeout: it runs no watchdog thread per call. Every port call carries
a budget, and the readiness suite is the gate on keeping it: `readiness-observe-bounded` for a read,
`readiness-check-bounded` for a check, and a bound on every other port and judge call the suite makes,
each failing a call the suite had to interrupt. A watchdog would add a thread per
call, and abandoning a call does not stop the provider's work, so it could only report what the
unseen-end mark already reports. A call that never answers also blocks no cleanup. Release does not
wait on in-flight admissions: a verified release ends every call admitted in the environment and drops
their admissions, and a cancel meanwhile reports its stop uncertain. A test holds a judge call in its
read, then cancels (uncertain) and releases (applied, the entry released with nothing in flight); the
read returns later and the call is receipted failed. Exec works the same way on main
(`test-an-exec-outliving-its-environment-still-returns`), so no admission needs to lapse for either.

Limits of this change:

1. Only the fake implements the port. The Kubernetes provider's observer and check runner are PR 3.
2. Every not-ready reason is retried, unless the command failed, until the attempts or the deadline
   end the call.
3. The verdict reports only the last snapshot; earlier snapshots leave no record but the checks the
   provider ran.
4. Checks run in declaration order, one at a time.
5. The provider suite `run`, on main, still releases each check's environments without a bound, so a
   deprovision that never returns holds it. Only `run-readiness` bounds its cleanup here.

Open questions:

1. Which reasons are terminal. `job-failed`, `policy-refused` and `image-architecture-mismatch` may not
   change within one call, so retrying them only spends the wait.
2. `judge!` checks for the port before the forged-tenant check, so a forged tenant on a provider
   without the port is refused `readiness-unsupported` rather than as a forged tenant.

## Testing Plan

1. `fake_readiness_test`: the fake reads an empty environment as a valid, ready `ObservedState` with the
   target's UID and namespace, or what `:fake/observed-fn` makes it. HTTP and TCP checks reach a
   listed Service only on its port and only with a ready endpoint; another port or Service is not
   reached. A command check returns the exec function's exit and passes the timeout through. A read
   longer than its budget waits only the budget and returns `observe-timeout`. A `sleep` check inside
   its budget waits and exits 0; one past it, even by `Long/MAX_VALUE` seconds, waits only the budget
   and times out; `-1` or a word exits 1 without waiting. An exec of `sleep 20` with an interrupt
   pending answers at once, the flag kept, without waiting.
2. `judge_settings_test`: the shipped bounds are valid; one override merges over them. Refused, naming
   the key: an attempt count of 0, a fractional interval, a nil timeout, a misspelled key, and a
   `:judge` that is not a map. The default pause returns false when the thread is interrupted and
   leaves the interrupt flag set.
3. `judge_test`, on a fake clock:
   1. a ready environment is judged ready from its state and both checks, in order; the verdict and
      receipt are valid, and no admission is left in flight. A nonzero command exit gives
      `command-failed` (87), on the receipt too;
   2. checks share the deadline: with 20-second checks and a 30-second declaration the second gets
      10 seconds and the third none (`readiness-timeout`, 86); a 25-second cap bounds a 900-second
      declaration;
   3. a provider without the port is refused, `readiness-unsupported`; a state naming another UID is
      refused, `uid-mismatch`, and one with the right UID under another namespace fails,
      `namespace-mismatch`, with nothing in flight; no check runs in either;
   4. a namespace gone from the provider fails the call and clears its admission; a state that fails
      its schema gives the classifier's `invalid-evidence`; a check whose end was unseen keeps the
      admission in flight and is not retried;
   5. invalid input (no checks, a string exit code) is refused with no receipt;
   6. a snapshot not ready is taken again after the interval and then ready; the attempts, the
      deadline and the cap each end the retries with the last verdict (`dependency-unready`, 84),
      after the expected pauses;
   7. a requester's command exit of 1 ends the judge after one snapshot and no pause, its verdict
      decided by the unready state (`dependency-unready`, 84); an exit of 0 is retried as usual;
   8. a pause cut short returns the verdict so far; a cancel or a grant revocation during the pause
      ends the call refused, `environment-cancelled` or `grant-inactive`, with nothing in flight;
   9. a cancel during the retry's grant lookup ends the call refused, and a lookup that outlasts the
      deadline ends it with the last verdict; either way nothing is read after it;
   10. a check timeout, a declaration and cap, or a retry interval of `Long/MAX_VALUE` seconds still
      ends in a receipted verdict, with no pause;
   11. a read slower than a one-second declaration ends the call at one second, `observe-timeout`,
      receipted failed, with no check run and nothing in flight;
   12. a judge interrupted during a read returns `observe-interrupted`, receipted failed, with its
      admission cleared; one interrupted during a check returns `check-interrupted`, receipted failed,
      with its admission kept as an unseen end. Either way the thread's interrupt flag is still set;
   13. a cancel while a check runs reports the workload's stop uncertain, not applied, and nothing is
      left counted in flight once the check ends;
   14. with the memory, file and journal ledgers: a judge interrupted during a read clears its
      admission, one interrupted during a check marks its admission's end unseen, both written to the
      ledger and receipted failed; one interrupted during a retry's pause returns its last verdict,
      receipted applied, with its admission cleared. Each returns with the interrupt flag set, and the
      next judge on the same ledger settles and is receipted applied. An exec its provider answered with an interrupt
      (as `kubectl-interrupted`) is marked unseen in each ledger, returns with the flag set, and the
      next exec runs;
   15. with the file and journal ledgers, another thread interrupts the caller while the settling write
      runs: a ready check is receipted applied with its admission cleared, a check whose end is unseen
      is receipted failed with its mark written, and the caller returns with the flag set. Before the
      fix both writes failed;
   16. while a judge call's read has not returned, its admission is in flight, a cancel is
      uncertain, and a release is applied and leaves the entry released with nothing in flight. The
      read then returns, and the call ends failed and is receipted.
4. `readiness_conformance_test`: the fake passes `run-readiness`. `within` returns a value, rethrows a
   throw, and for a call still running at its bound returns no answer with its daemon thread
   interrupted. A fake whose read never returns fails the bounded read at its own bound, and the judge
   and fenced checks at the suite's bound on a check, while cleanup is still confirmed; one whose
   command check never returns, even when interrupted, fails the interrupt check at its bound. Both
   suites finish. A port that ignores its budget, runs until interrupted, then answers as if on time
   fails each bounded check that had to interrupt it: with such reads and sleeps the judge, fenced,
   bounded-read and bounded-check checks fail; with such commands the judge, fenced and bounded-check
   checks fail and the bounded read passes. A `sleep` that exits 0 at once fails the bounded check, and
   a read or check that overruns on `:clock-ms` fails its bounded check. `within` reports a late answer
   but `on-time` gives no answer for it, and an interrupt of the caller reaches the call's thread. The
   interrupt check fails for a provider that gives the expected answer without running the probe, one
   whose answer completes before the interrupt, and one that runs the check with nothing acquired, and
   passes for one whose interrupt-check command is held on a latch until the suite has read
   `checks-run` 50 times, past the 40 polls the old 200 ms cutoff allowed; the hold is counted, not
   slept. A provider without the port fails both port checks while cleanup and receipts still pass; a
   fake that reaches the absent Service fails the judge check, as does one whose every check fails; a
   port that runs a check for another UID fails the UID check. Each fake below passes the suite as it
   stood before the third review and fails it now: one that runs a check against the namespace before
   refusing another UID; one that takes a target without a UID as any UID, one without a namespace by
   its UID, or keywords by their names; one whose answer for another UID may still run; and one that
   refuses every target. A suite
   run without `:checks-run`, or with one that sees nothing, fails the UID check. A provider whose
   acquire fails fails all four port checks. An interrupted check reported stopped, answered with
   another anomaly, or returned with the flag clear fails the interrupt check. A provider that answers
   an interrupt before its check starts as nothing run still passes it, since the suite interrupts
   only once the check is counted. A provider whose read overruns a short budget, on a test clock the
   fake's wait moves, fails the bounded-read check. A fake whose deprovision never returns, even when
   interrupted, fails each readiness check at the cleanup bound, keeps the bounded check's timed-out
   answer beside it, and confirms no cleanup; the suite finishes. No test sleeps.
5. `lifecycle_test`: `uninterruptible` runs its work on another thread with the caller's bindings,
   returns its value, and passes on what it throws.
6. `work_test`: an exec whose provider throws a plain exception, or an `InterruptedException`, returns
   `provider-threw` or `provider-interrupted`, typed and marked as an unseen end. Its admission stays
   marked unseen, its receipt is failed with that reason, and the flag is set only for the interrupt.
   The next exec and the release then succeed.
7. The component's whole suite, run in one JVM: 248 tests, 1056 assertions, no failures.
   The existing tests pass unchanged.
8. Mutations, one at a time in one JVM, each reverted byte-identical: 110 mutants, each caught. In
   the judge they drop the UID check, the grant recheck, the recheck after a pause, the retry, the
   exit code and the receipt reason; swap the check timeout's `min` for `max`; run a check past the
   deadline; swallow a provider anomaly; ignore the cap; allow one attempt too many or a pause with
   no time after it; retry an anomaly; retry after a failed command, or stop after an exit of 0; and
   ignore a pause cut short. In the wiring they skip the port
   check, admit judging a cancelled environment and drop its grant check. In the fake they ignore
   the UID in either port operation, a Service's port or its endpoints, and the check timeout. In
   the settings they open the schema, allow zero attempts, reverse the override merge and skip the
   check in `create-controller`; one clears the interrupt flag in `pause`. In the suite they accept
   any verdict for the absent Service, any ready verdict, any answer for another UID, and return no
   port checks. For the review fixes they drop the entry recheck after the grant lookup, read after
   the deadline, read with no budget, have the fake ignore or wait past its read budget, multiply
   before clamping, let the suite ignore a read's time, and type `observe-timeout` as a fault. For the
   second review they let an interrupt escape a read or a check, clear the restored flag, mark an
   interrupted check as seen, and skip counting a check in flight or uncounting it. One drops the
   namespace comparison. For settlement they settle on the calling thread with the flag cleared, as
   d01e664bf did, run the work in place, drop setting the flag again after the wait, forget an
   interrupt that lands during the wait, return what the work threw, and drop the caller's bindings.
   For the third review the suite skips the read of the environment's own target, counts an answer
   that may still run as a refusal, passes the bounded read after a failed acquire, ignores a run
   under a refusal, takes the run count on trust, drops the target without a UID, without a
   namespace, or with keywords, passes an interrupted check reported stopped, with the flag clear,
   or as any anomaly, or skips the interrupt check; and the fake ignores `sleep`. For Copilot's note on
   test time, the suite interrupts without waiting to see the check start, and ignores `:clock-ms`.
   For the fourth review `leased` drops the catch; the thrown interrupt is caught as any throw or
   leaves the flag clear; a plain throw is cleared as ended; the thrown anomaly is always a fault. The
   fake's exec sleeps again; its `sleep` ignores the budget, accepts a negative duration, reads a
   timeout as an exit, waits the whole sleep on a timeout, or ignores `:fake/wait!`. For the fifth
   review the bounded read runs without its own bound, a readiness check without the suite's, and
   `within` leaves the thread uninterrupted, returns a throw, or runs on a thread that is not a daemon.
   For the sixth review an interrupted call's late answer counts, `within` reports an interrupted call
   as returned, keeps no late answer or does not pass on its caller's interrupt; the bounded check takes
   any answer, is untimed or is not run; the judge, fenced reads or fenced checks run unbounded; the
   fenced check takes any answer for its own check; the bound on a check takes a late answer; the
   declaration's timeout is fixed; the interrupt check drops its acquired, running or unanswered
   guard, or all three; and it stops waiting for the check to start after 200 ms again. For Copilot's
   note on cleanup the suite releases without its bound, either way, passes a check whose cleanup did
   not answer, or counts that cleanup confirmed.
9. clj-kondo and stratum-lint are clean.

## Deployment Plan

Nothing deploys. The components are opt-in, and only the fake implements the port.

## Related Issues/PRs

Issue #2511; parent tracker issue #2439. Builds on #2752.

## Checklist

- [x] Readiness port beside the provider protocol, implemented by the fake
- [x] Judge bounds in EDN config, validated when the controller is created
- [x] `judge!` with retries, deadline and re-checked admission
- [x] Readiness conformance suite, passed by the fake
- [x] Gate 1 and gate 2 reviews before the first push
- [ ] CI green, Copilot threads resolved, squash-merged

MINIFORGE_PR_BUDGET_OVERRIDE: 1407 reportable lines. Review fixes to the port, judge! and suite contract.

The port, the operation, its bounds, the retry and the conformance suite form one reviewable contract. The lines
over 600 are review fixes to that contract: the failed-command fix, the recheck after the grant lookup, the
overflow-safe conversions, the read budget, the fake's interrupt handling and in-flight count for checks,
settling a leased call where no interrupt reaches it, the observed namespace check, port checks that fail
when they prove nothing, a suite whose tests do not sleep, a fake whose `sleep` keeps to its budget,
a provider throw settled in `leased`, a suite that cannot hang on a port that never returns, one that
fails a port that keeps its budget only when interrupted, an interrupt check that proves the check was
in flight, and a bound on the suite's cleanup, with their tests.
