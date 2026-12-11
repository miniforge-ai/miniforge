<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent-environment): judge spans and a per-call summary through an optional `:spans!` port

## Overview

For issue #2511: the readiness judge reports where each call's time goes. A controller given the new,
optional `:spans!` port times every `judge!` call, snapshot, state read, check and pause on its clock
with the `latency` component. After the call's receipt is written, `:spans!` receives one vector: the
spans, the call span, then a summary of the call (its bucket, each part's time and share, the largest
part, the snapshot count and the reason that ended it). A controller without `:spans!` times nothing.
Receipts stay on `:emit!`: receipts are the audit channel and spans are telemetry, so they do not share
a sink. A design note at the end uses these numbers to weigh ways to make the judge faster without
weakening its verdict.

## Layer

Adapter wiring in `agent-environment`, and one change to the `latency` component (#2783, merged):
`timed` hands each span to a `keep!` function and throws a part's throwable on unchanged, after keeping
its span. Base branch: `feat/agent-environment-check-observe` (#2775).

## Motivation

Judge calls should be faster without losing much quality. The first step is to see where their time goes,
in the units a person waiting feels: a call that moves from `:latency/waiting` to `:latency/attention` is
a change worth making; one that stays in its bucket is not.

## Changes in Detail

1. `interface/create-controller`: an optional `:spans!` option, a function of one batch, validated as a
   function when given. A new `telemetry-failures` reads `{:telemetry/failures n :telemetry/last a}`: how
   many batches `:spans!` refused, by a throw or an anomaly, and the last refusal. Receipt emit failures
   are not counted there. `controller/create` holds the port in `:controller/spans!`, nil without the
   option, and that count in `:controller/telemetry-failures`, one atom per controller.
2. `lifecycle/judge`:
   1. `timer` times a thunk as a span on the controller's clock, tags it with the snapshot's attempt,
      and keeps it as it ends, a part that threw too. Without `:spans!` it runs the thunk as it is, and
      the call is not timed either, so an unconfigured controller pays nothing;
   2. spans: `:judge/call`; `:judge/snapshot` (parent the call); `:judge/observe` and each `:judge/check`
      (parent the snapshot, the check's name and kind as attributes); each `:judge/pause` (parent the
      call);
   3. `batch` is the spans in the order they ended, then the call span, with `:judge/snapshots` (the
      snapshot spans counted) and `:judge/reason` (the verdict's reason or the anomaly's subtype), then
      `latency/summary` over the reads, checks and pauses. Snapshot spans are left out of the summary,
      since they contain the reads and checks;
   4. a provider call that throws, plainly or as an interrupt, still yields a batch. The spans that ended
      before it are kept; the part that threw, and the snapshot and call spans around it, end at the
      throw marked `:span/outcome :threw`. The call span and summary carry, as `:judge/reason`, the
      reason the receipt gives: `support/thrown-reason` classifies the throw for both, and `answered`
      uses it too, so the two cannot drift. The throw then goes on to `leased`, so its anomaly
      (`provider-threw` or `provider-interrupted`), its failed receipt and the interrupt flag set again
      are as before, and the batch follows the receipt as on success;
   5. `spans-sent!` hands the batch to `:spans!`. A throw (as `spans-refused`, a fault) or an anomaly is
      counted in `telemetry-failures` and goes no further: the judge's result and receipt are the same
      as without the port.
3. `lifecycle/leased` takes an optional `settled` thunk, run after `finish!` writes the receipt, on the
   same `uninterruptible` settlement thread (#2775). `judge!` passes `spans-sent!` there. So the batch
   always follows the receipt, a slow or failing sink can neither delay nor fail the receipt (one that
   blocks does hold the caller, which waits for its settlement thread), an
   interrupt aimed at the caller cannot close a sink's file channel, and the batch costs no thread of its
   own: one settlement thread per judge call, as before, and none per span. Whether `:spans!` only
   publishes in memory is the caller's choice: no production code wires a controller yet (the tests and
   agent-worker's test fixture do, with atoms), so the controller does not assume it, and the settlement
   thread covers a sink that does file or channel I/O.
4. `latency/timed` changes its contract, which is the merged component's API. It is now
   `(timed clock keep! fields thunk)`: it calls `keep!` once with the span and returns the thunk's
   value. A thunk that throws has its span kept, ended at the throw and marked `:span/outcome :threw`;
   then the same throwable is thrown on, the same object and type, with a failure in `keep!` attached as
   suppressed unless it is that throwable itself. Before, it returned
   `{:latency/value v :latency/span s}` and a throw left no span. Handing the throwable back as data
   was rejected in review: a caller that read only the value would turn a throw into nil. No code on
   main calls `timed`. `Span` takes `:span/outcome` as an optional key.
5. `deps.edn`: `agent-environment` depends on `latency`.

## Testing Plan

1. `judge_test`:
   1. a call on a paced fake (reads 100 ms, commands 300 ms, an api Deployment ready at 8 s) with a 5 s
      retry interval is ready at its third snapshot. Exactly one batch arrives, after the call's applied
      receipt. Its eleven spans, in order, are each snapshot's read (100 ms, `:latency/flow`), check
      (400 ms, named and kinded) and snapshot (500 ms), and the two 5 s pauses (`:latency/attention`),
      each tagged with its attempt and valid as a `Span`. Then the 11.5 s call span (`:latency/waiting`,
      3 snapshots) and its summary: reads 300 ms, checks 1200 ms, pauses 10000 ms, the pause largest;
   2. a state naming another environment sends the read and snapshot spans, then a call span with the
      `uid-mismatch` reason;
   3. a judge interrupted during its read writes its receipt, then sends its batch (read, snapshot, call,
      summary), each with the interrupt flag clear, and returns with the flag set;
   4. without `:spans!`, `latency/timed` is never called, the verdict is the same, and nothing is counted
      as failed; with it, the call is timed. A `:spans!` that is not a function is invalid input naming
      `:spans!`;
   5. a `:spans!` that throws, or one that returns an anomaly: two judge calls each give the same ready
      verdict and an applied receipt, and both failures are counted, the last kept: `spans-refused` as a
      fault for the throw, the anomaly as returned;
   6. a `run-check!` that throws at the second of two checks, or is interrupted there, and an
      `observe-state` that throws: each call returns its anomaly (`provider-threw`, or
      `provider-interrupted` with the flag set again), the failed receipt comes first, then one batch
      with the spans that ended and the thrown ones marked `:threw`, each a valid `Span`, then a summary
      counting one snapshot. The call span and summary name the receipt's reason;
   7. the existing tests are unchanged: their controllers have no `:spans!`.
2. `latency` `interface_test`:
   1. a value comes back as is, the same object, after `keep!` got the span;
   2. a thunk that throws `ArithmeticException`, `InterruptedException` or `StackOverflowError` has its
      span kept first, ended at the throw, marked `:threw` and valid as a `Span`; the caller catches the
      same throwable, with nothing suppressed;
   3. a thunk that sets the interrupt flag and throws leaves the flag set;
   4. a `keep!` that throws on the throw path is attached as suppressed to the thunk's throwable, which
      is what the caller catches; a `keep!` that throws the thunk's own throwable leaves it unchanged,
      with nothing suppressed.
3. Mutations, one at a time in one JVM, each reverted byte-identical: 30 mutants, each caught. They send the
   spans without the call span and summary, sum the snapshot spans into the summary, drop the attempt, the
   anomaly's reason or a check's name and kind, send the batch before the receipt or on the calling thread,
   let a throwing `:spans!` escape, leave a returned anomaly or the last failure uncounted, time the parts or
   the call without a port, leave the read, check or pause untimed, count one snapshot, and accept any
   `:spans!`. For the throw path they send nothing, drop the part that threw, leave the thrown span
   unmarked, take `:span/outcome` out of `Span`, drop the reason on a throw, or classify an interrupt
   as a plain throw. In `latency/timed` they swallow the throw, wrap it, skip `keep!` on a throw or on
   a value, drop the suppressed failure, drop the guard against suppressing the throwable in itself,
   or let a failing `keep!` replace the throw.
4. The component's whole suite: 253 tests, 1095 assertions, no failures. The latency
   and agent-worker tests: 28 tests, 150 assertions, no failures.
5. clj-kondo and stratum-lint are clean.

## Design note: a faster judge without a weaker verdict

The rule the judge keeps: a ready verdict needs every declared check to pass on one snapshot whose state
read was ready. Anything below keeps that rule.

What the spans show on the paced fake. With a 5 s interval the call takes 11.5 s (`:latency/waiting`):
pauses 10 s (87%), checks 1.2 s (10%), reads 0.3 s (3%), three snapshots. With the shipped 15 s interval
the same environment is judged in 16 s, two snapshots, pauses 94%. The environment was ready at 8 s; the
call spends the rest waiting for its next look. Pauses dominate; checks are second.

Options, with expected gain and risk to the verdict:

1. Adaptive pause: start at 1 s and double up to the configured interval (15 s). On the paced fake the
   snapshots fall at 0, 1.5, 4 and 8.5 s, and the call is ready at 9.0 s (`:latency/attention`) instead
   of 16 s (`:latency/waiting`). After the environment turns ready, the judge waits at most about as long
   as it has already waited, not a full interval. Risk to the verdict: none; every snapshot is judged by
   the same rule. Cost: more snapshots early, so more reads and checks against a slow-starting
   environment. Recommended; it changes the bounds config (a first interval beside the cap), so it goes
   in a further PR stacked on this one, with its own tests.
2. Skip the checks on a snapshot whose state is not ready. Every state reason (`policy-refused` through
   `dependency-unready`, exit codes 80 to 84) outranks both check reasons (`check-failed` 85,
   `readiness-timeout` 86) in `reasons.edn`, so such a snapshot's ready flag, reason, exit code and
   endpoints are the same with or without its checks; only its steps differ. Gain: the check time of
   every unready snapshot (10% here, more where checks are slow). Risk: a verdict returned from a skipped
   snapshot (the last one, or one whose pause was cut short) would list its checks as not run. Safe only
   on snapshots a retry follows, and the pause being cut short then needs the checks run before
   returning. Deferred until the spans from a real cluster show checks are a large share.
3. Bounded concurrent checks. Gain: check time divided by the concurrency. Risk: command checks with
   side effects or an order between them, and load on the environment. It needs an opt-in in the
   declaration, which is #2752's contract, so it is an operator decision. Deferred.
4. Terminal reasons, for the operator to decide. Proposed, not implemented:
   1. `image-architecture-mismatch`: terminal. An image digest's architectures do not change within a
      call. Caveat: a mixed-architecture node pool might reschedule the pod onto a matching node.
   2. `policy-refused`: terminal for an admission denial, which a retry cannot change; not for a webhook
      that failed to answer, which is transient. The observer (PR 3) must tell the two apart first.
   3. `job-failed`: terminal once the requester's command has exited, since nothing will recreate the
      Job; not while the tool still runs (such as `tilt up`), which may recreate it.
   4. Not terminal: `service-without-endpoints`, `dependency-unready` and `check-failed` are normal
      while a stack starts.
5. Watch-based observation, in PR 3: the Kubernetes observer could wake the judge when the namespace's
   state changes, instead of waiting out the pause, with polling kept as the fallback. Gain: the judge
   sees ready within moments of the change. Described only; it belongs to the observer.

## Deployment Plan

Nothing deploys. The components are opt-in; only the fake implements the readiness port.

## Related Issues/PRs

Issue #2511. Stacked on #2775; builds on the latency component, #2783.

## Checklist

- [x] Spans for the call, snapshots, reads, checks and pauses, on the controller's clock, only with `:spans!`
- [x] One batch per call through `:spans!`, after its receipt, on the settlement thread
- [x] A failing `:spans!` counted in `telemetry-failures`, never failing the judge
- [x] A provider throw still sends the spans before it, and the thrown ones, after the receipt
- [x] Design note from the spans
- [ ] CI green, Copilot threads resolved, squash-merged
