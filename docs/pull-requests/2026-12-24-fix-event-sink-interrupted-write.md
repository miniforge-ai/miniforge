<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(event-stream): an event published on an interrupted thread keeps its file

## Overview

PR 4f0 of 27 that replace PR #2263. Branched from main; PR 4f (#3303) depends on it, so this PR merges first. The
event file sink publishes each event through file-durability's `publish-bytes!`, which writes through a `FileChannel`,
and a `FileChannel` closes itself when an I/O call starts on an interrupted thread. On main, an event published on an
interrupted thread therefore reached the in-memory stream and its subscribers but not its event file. With this PR,
the file sink's `publish-durably!` holds off a pending interrupt for the publication and sets it again afterwards, as
`workflow.checkpoint-store` already does: it takes the flag with `Thread/interrupted`, publishes, and sets the flag
again in a `finally` when it was set. That step is `resource-cleanup`'s `holding-interrupt`, taken out of its cleanup
code and exported. `publish-bytes!` and the other file-durability writers are unchanged (Known Limits 2). An interrupt
that arrives during the publication still fails it (Known Limits 1). Because a gate decision is acknowledged only once
the sink has written it, workflow's `emit-phase-decision!` now refuses the decision on an interrupted thread, checking
the flag before it publishes the decision and again after, so a cancelled run still stops at its next gate, as it did
on main (Motivation 4). For that second check to see an interrupt, event-stream's core now sets the interrupt when a
sink or subscriber throws an `InterruptedException`, directly or as a cause (Changes 4).

## Motivation

1. A release step that fails with `:interrupted?` returns to the release phase with the thread's flag set. The phase
   then publishes `:agent/completed` (`phase/emit-agent-completed!`) and the milestone failure
   (`phase/emit-phase-milestone!`). On a legacy stream, the kind the CLI and the workflow runner create, each event
   goes from `event-stream.core/publish!` through `deliver-to-sink!` to the file sink's `publish-durably!`, then to
   `publish-bytes!`. There the channel's first write threw `ClosedByInterruptException`. The sink printed "Event sink
   write failed", `deliver-to-sink!` recorded `:sink/persisted? false`, and the event had no file. Nothing threw.
   With main's sink, the event-file test below fails on exactly that: both events are in the stream and the flag is
   still set, but neither has a file.
2. On main this happens after `release-executor.git/exec!` is interrupted (it sets the flag again) when no later git
   call clears it, and after `workflow.dag-loop` cancels a task's future or `trigger/cancel-run!` cancels a run. PR 4f
   keeps the flag on every local git call in release-executor's `git.clj`, so without this PR the loss happens on more
   interrupted release steps.
3. The hold-off is in the sink, not in `publish-bytes!`. In `publish-bytes!` it would let a thread already cancelled
   write for that function's other callers too. In effect-transaction, a guarded commit of a record kept for an owner
   store would then write its `:committing` claim, fail at the claim's confirmation, and end the effect `:failed`,
   where main leaves the record `:proposed` and returns a `:fault`. A cancelled thread should not advance an effect's
   state, and that is not this PR's subject. The lost event files are the defect PR 4f makes more frequent, and the
   sink is where they are written.
4. One caller decides control flow on the sink's write. A gated phase's `:gate/decision` goes through
   `publish-persisted!`, which on a legacy stream acknowledges it only when the file sink wrote it. On main, a pending
   interrupt failed that write, so the decision was refused and the phase failed before the DAG handoff and the
   transition. With the sink's hold-off alone, the decision would be acknowledged and the cancelled thread would go on
   into the next phase, since nothing in `execution-step` reads the flag. The file sink is the only durable sink in
   production code, so on main every gate decision made with an interrupt pending was refused. A current-profile stream
   refuses there too, because its journal checks the flag. An interrupt can also arrive after a first check, while the
   decision is built and published but before the file sink takes the flag. The sink then holds it off and writes; on
   main it failed the channel's first call. `emit-phase-decision!` now checks the flag before publishing and again
   after `publish-persisted!` acknowledges, on every stream, as
   `gate-decision-acknowledgment-test/interrupted-publication-refuses-and-restores-the-interrupt` already expects for
   an interrupt thrown from the publication. The other `publish-persisted!` callers are unaffected: control-plane's
   full-stop audit requires a current stream, and workflow's environment `publish-persisted!` is a plain `publish!`.

## Changes in Detail

1. `resource-cleanup`:
   1. `holding-interrupt` (new in `boundary.operations`, exported from the interface) calls `f` with the thread's
      pending interrupt cleared, and sets it again in a `finally` when it was set on entry. An interrupt that arrives
      while `f` runs sets the flag itself, and the `finally` leaves it set unless `f` cleared it. It uses slingshot's
      `try+` (rule 211) with no catch clause.
   2. `capture-cleanup`, which `finish!` and `after-failure!` use, did the same inline and now calls it. Its behaviour
      is unchanged. Taking the step out keeps one copy of it for both components (code-quality: a utility is not
      copied between components).
2. `event-stream.sinks.file`:
   1. `publish-durably!` runs `disk/publish-bytes!` through `resource-cleanup/holding-interrupt`. Its docstring says
      why.
   2. The rename callback, an anonymous function before, is `move-into-place!` (new, private), unchanged.
      `publish-durably!` moved from Layer 0 to Layer 1, and `file-sink` from Layer 1 to Layer 2.
   3. event-stream already depends on resource-cleanup, and resource-cleanup depends on no other brick, so no
      dependency is added and none can form a cycle. `poly check` reports OK.
3. `workflow.execution-events/emit-phase-decision!` reads the flag with `.isInterrupted`, which leaves it set, twice:
   before it builds or publishes the decision, and after `publish-persisted!` returns an acknowledgment
   (`unless-interrupted`, new, private). When the flag is set, the function returns `decision-failure :interrupted`: an
   `:unavailable` anomaly with workflow's `:gate/decision-unacknowledged` text and `:gate/publication-reason
   :interrupted`, like the function's other own refusals (a missing envelope or stream, an unconfirmed receipt, and
   `:exception` for a thrown exception, `InterruptedException` included). A refusal that `publish-persisted!` returns
   passes through with event-stream's text, as on main, even when the thread is interrupted. The step then refuses
   the boundary, as for any refused decision.
   1. With an interrupt pending, the decision is neither built nor published; test 5 checks that it is not published.
      On main, on a legacy stream, the refused decision still reached the in-memory stream and its subscribers, took a
      sequence number, and the execution error carried event-stream's not-persisted text. Now subscribers see no
      decision event from a cancelled run, and the error carries workflow's text. On a current-profile stream, main's
      journal refused the decision before it reached the stream; now the first check refuses before the journal is
      reached, and the error carries workflow's `:interrupted` where it carried the journal's anomaly.
   2. An interrupt that arrives after the first check and before the file sink takes the flag is held off by the
      sink, so the decision is published and its file is written, and the step still refuses. One that arrives during
      the sink's channel calls fails the write, as on main (Known Limits 1), and that refusal keeps its reason.
   3. The second check also refuses where main acknowledged: when the interrupt arrives after the decision was
      written and before `publish-persisted!` returns. On a legacy stream that is after the file sink's last force,
      while the event is recorded and delivered to subscribers; on a current-profile stream, after the journal
      commit. No production code creates current-profile streams (Known Limits 5).
   4. `interrupted-publication-refuses-and-restores-the-interrupt`, an existing test, now reads the flag through
      `step-and-flag`, so a step that throws cannot leave the flag set for later tests, which the first check would
      refuse. `step-and-flag`, `interrupt-then` and `refusal-data` (new) and `assert-refused` (moved from the brick
      test) are in `workflow.gate-decision-test-support`, which the brick test and test 9 share.
4. `event-stream.core`'s `deliver-to-sink!` and `deliver-to-subscriber!` catch what a sink or subscriber throws and
   log it, so a failing one does not break the publication. Both run for `publish!`, and `deliver-to-subscriber!` for
   `replay!` too. They now:
   1. Set the thread's interrupt after the log call when the caught exception, or one of its causes, is an
      `InterruptedException` (`boundary.critical/restore-interrupt!`, new, which walks the causes with
      resource-cleanup's `find-cause`). A blocking JDK call clears the flag when it throws one. Without this, a
      subscriber that blocked interruptibly on the decision (a sleep, a queue put, a timed deref) would clear an
      interrupt the file sink had held off, the second check would not see it, and the step would go on; on main the
      sink's write failed and the gate refused. A later sink or subscriber of the same publication, and a later
      `replay!` call on the same thread (such as the dashboard watcher's next event), now sees the interrupt, where on
      main the first one that blocked consumed it. After a failure `deliver-to-subscriber!` returns nil, where it
      returned the log call's result; its one caller, `deliver-to-subscribers!`, ignores it.
   2. Keep main's plain `try` and `(catch Exception e)`, as a reasoned exception to rule 211, and a code comment says
      why. These are existing catch sites that catch one Java class. Rule 211's migration posture, item 1, says: "If
      you're already editing a callsite for unrelated reasons and the component already imports slingshot, switch
      the form to `try+` — essentially free." Event-stream imports slingshot, but in slingshot 0.12.2 the switch is
      not free here, because it changes what is caught. A `try+` builds its context before any selector runs, with
      `support/unwrap-all`, which "Searches Throwable t and its cause chain" for an `ex-info`:
      1. The selector sees the ex-data of the first `ex-info` among the causes, so `(catch Exception e)` under
         `try+` lets an `ex-info` escape.
      2. A selector that takes anything but an `Error` swallows an `Error` caused by an `ex-info`, where main lets
         it propagate.
      3. The walk follows `getCause` with no cycle check, so an exception whose causes form a cycle never returns.

      Two tests in `publish-helpers-test` pin the first two (Testing Plan 10); the cycle has no test. Correcting the
      rule's claim that the switch is free is a separate standards change.
   3. The causes do not say which thread was interrupted, so an `InterruptedException` from another thread sets the
      publishing thread's flag too (Known Limits 8).
5. What runs with the flag cleared: the publication only, which is `publish-bytes!`'s channel writes and forces, the
   rename (`Files/move`) and the ancestry check's directory forces. None of them reads the flag: file-durability's
   `io`, `channel` and `ancestry` and the sink call neither `isInterrupted` nor `Thread/interrupted`. The event's
   directory, its temporary file and the removal of the temporary after a failure are made outside the hold-off; none
   of them uses a channel.
6. Each `publish-bytes!` call opens its own channel and closes it before returning, so an interrupt cannot close a
   channel that a later event would use.
7. An interrupt that arrives after the publication's last channel call (the final force) leaves the publication
   successful with the flag set.

## Testing Plan

1. `resource-cleanup.interrupt-cleanup-test/holding-interrupt-clears-a-pending-interrupt-and-sets-it-again` (brick,
   new): `holding-interrupt` returns what `f` returns, and `f` runs with the flag clear. With an interrupt pending on
   entry, the flag is set again when `f` returns and when it throws. With none pending, it stays clear. An interrupt
   that `f` itself makes is left set. It uses no files and no other threads.
2. `event-stream.interrupted-file-sink-integration-test/the-file-sink-writes-on-an-interrupted-thread-and-keeps-the-interrupt-test`
   (projects/miniforge, new), with a file sink in a temporary directory:
   1. On an interrupted thread, the event's file is written and the thread is still interrupted.
   2. On a thread not interrupted, the file is written and the flag stays clear.
   3. A non-empty directory where an event's file would go makes the sink's rename fail. On a thread not interrupted,
      that alone fails the write, and the flag stays clear. On an interrupted thread the write fails too, and the
      thread is still interrupted. In each case the sink prints its warning (each captured on its own), and the
      occupying directory is left as it was, with no temporary file beside it. With the hold-off removed, the
      interrupted case still fails, for the interrupt rather than the name; what it shows is the kept flag.
3. `phase.interrupted-telemetry-integration-test/a-failed-phase-on-an-interrupted-thread-writes-its-event-files-test`
   (projects/miniforge, new): on an interrupted thread, `emit-agent-completed!` and `emit-phase-milestone!` with a
   failure outcome publish through a stream whose only sink is a file sink in a temporary directory. Nothing throws,
   both events have their files, matched by event id, and the thread is still interrupted afterwards.
4. `effect-transaction.interrupted-commit-integration-test/an-interrupted-guarded-commit-leaves-the-proposal-test`
   (projects/miniforge, new): a guarded commit of a record kept for an owner store, whose admission interrupts the
   thread before the claim is written, returns a `:fault` anomaly, the stored record is still the proposal, the effect
   is not sent, and the thread is still interrupted. That is main's behaviour, and this PR leaves it.
   effect-transaction does not use the event sink; of this PR's changes it reaches only `capture-cleanup`, through
   file-durability's cleanup, and it passed against M1 to M6. It guards the design not taken: with the hold-off put in
   `publish-bytes!` instead (that version of file-durability's `io.clj` first on the classpath), it fails 3
   assertions, and the effect ends `:failed`.
5. `workflow.gate-decision-acknowledgment-test/pending-interrupt-refuses-before-publication` (brick, new): a gated
   phase on a legacy stream whose durable sink always writes, on an interrupted thread. The step refuses the boundary
   (`assert-refused`: failed, neither the DAG handoff nor the transition ran, recorded failed with its
   output kept), no decision is published, the refusal's reason is `:interrupted`, and the thread is still
   interrupted.
6. `workflow.gate-decision-acknowledgment-test/interrupt-during-publication-refuses` (brick, new): the same, with a
   durable sink that interrupts the thread when it writes the decision and succeeds, as the file sink does with an
   interrupt that arrives before it takes the flag or after its last channel call. The decision is published, and the
   step still refuses with reason `:interrupted` and keeps the flag.
7. `workflow.gate-decision-acknowledgment-test/failed-write-on-an-interrupt-keeps-its-reason` (brick, new): the same,
   with a durable sink that interrupts the thread and fails, as the file sink does with an interrupt during its
   channel calls. The step refuses with the publication's reason, `:sink-write-failed`, not `:interrupted`, and keeps
   the flag.
8. `workflow.gate-decision-acknowledgment-test/interrupt-cleared-by-a-subscriber-still-refuses` (brick, new): the
   stand-in sink of test 6, plus a subscriber that awaits an open latch on the decision, which on the interrupted
   thread throws and clears the flag. The step refuses with reason `:interrupted` and keeps the flag.
9. `workflow.gate-decision-journal-integration-test/pending-interrupt-refuses-before-a-current-journal-test`
   (projects/miniforge, new): test 5 on a current-profile stream, through workflow's existing journal fixture
   (`phase-event-test-support/with-stream`). Nothing reaches the journal, and the step refuses with reason
   `:interrupted`.
10. `event-stream.interrupt-delivery-test` (brick, new): a sink and a subscriber that throw an
    `InterruptedException`, and a sink and a subscriber that throw one wrapped in `ex-info`, each leave the publishing
    thread interrupted, though it was not interrupted before; a sink or subscriber that throws an `ex-info` with no
    `InterruptedException` among its causes leaves it clear. Two new tests in `event-stream.publish-helpers-test`
    keep the catches plain: `deliver-to-sink!` and `deliver-to-subscriber!` still catch an `ex-info`, and an
    `AssertionError` caused by one still propagates. Tests 5 to 9 clear the flag even when the step throws, and
    tests 5 to 8 and 10 use stand-in sinks or none.
11. Placement (polylith.mdc): tests 2 to 4 and 9 write real files, and they are in projects/miniforge/test, beside
    the other real-file publication tests. In the last JVM run, tests 2 to 4 took 149, 121 and 259 ms on their first
    runs and 63 to 153 ms after. Test 9 writes a current-profile journal in a temporary directory. It was first in
    the brick, beside the existing current-journal test there, and moved because its first JVM run took 119 ms in one
    of three runs of the suite (65 and 87 ms in the others) and up to 116 ms under babashka on a loaded host; in the
    last run it took 58 ms first and 6 to 14 ms after. Tests 1, 5 to 8 and 10 use no files and stay in their
    components; under babashka each took 9 ms or less, and on the JVM test 8 took 36 to 55 ms on its first run and 2
    to 11 ms after. The existing brick test `durable-decision-advances-through-a-current-journal` took 206 to 269 ms
    on its first JVM run; it predates this PR and stays where it is.
12. Mutants, run under babashka by putting a changed source file first on the classpath:
    1. M1 to M4 and M6 change `holding-interrupt` in resource-cleanup's `operations.clj`. M1: the flag is read with
       `isInterrupted` instead of being cleared. M2: the `finally` does not set the flag again. M3: the `finally` sets
       the flag whether or not it was set. M4: the `finally` clears the flag. M6: the flag is set again only when `f`
       returns, not when it throws.
    2. M5: the sink's `publish-durably!` calls `publish-bytes!` without `holding-interrupt`.
    3. M7 to M11 change `emit-phase-decision!`. M7: neither check (main's `execution_events.clj`). M8: both checks read
       the flag with `Thread/interrupted`, which clears it. M9: no check after publication. M10: no check before it.
       M11: the second check replaces a refusal too.
    4. M12 to M18 change event-stream: M12, M13, M17 and M18 its `core.clj`, M14 to M16 its `boundary/critical.clj`.
       M12: `deliver-to-subscriber!` does not call `restore-interrupt!`. M13: `deliver-to-sink!` does not. M14:
       `restore-interrupt!` checks only the exception itself, not its causes. M15: `restore-interrupt!` does nothing.
       M16: it always sets the flag. M17: both catches are `try+` with `(catch Exception e)`. M18: both are `try+`
       with a selector that takes an `Exception` or any value that is not a `Throwable`, as in commit 553ae80f4.

    All eighteen are killed. Test 2 kills M1 to M5, and test 3 kills M1, M2, M4 and M5. resource-cleanup's
    `interrupt-cleanup-test`, which holds test 1, kills M1 to M4 and M6. Only it kills M6: the sink's publication
    returns a failure as an anomaly rather than throwing. Tests 5, 6, 8 and 9 kill M7 (9, 8, 8 and 1 assertions; test
    9's is the reason, since main's journal refuses too) and M8 (1 each). Tests 6 and 8 kill M9 (8 each), tests 5 and 9
    kill M10 (1 each: test 5's decision is published, and test 9's step is refused by the journal, without the
    `:interrupted` reason), and test 7 kills M11 (2). Test 8 kills M12 and M15 (9 each). Test 10's
    `interrupt-delivery-test` kills M12 and M13 (2 each), M14 (2: the wrapped cases), M15 (4) and M16 (2). M17 lets a
    stand-in sink's `ex-info` escape: test 7 fails 2 assertions, and test 10 has 4 errors in `interrupt-delivery-test`
    and 2 in its selector tests. Only the selector tests kill M18 (2). Test 4 passes against all of them. With main's
    sink first on the classpath, test 2 fails 1 assertion and test 3 fails 2; the others pass. With main's core, test 8
    fails 9 assertions and test 10 fails 4. A first check moved after the decision is built (it then takes a sequence
    number) is not killed, nor is `restore-interrupt!` moved before the log call. One-off checks outside the PR, with a
    real file sink behind a sink that interrupts the thread on the decision, refuse at head, with and without a
    subscriber that sleeps; with M9 the step goes on to the DAG handoff and the transition, and with main's core it goes
    on when the sleeping subscriber is there.
13. Under babashka, 135 test namespaces: resource-cleanup's, file-durability's, event-stream's (test 10 included) and
    phase's, workflow's gate, step, transition, checkpoint, operator-control and trigger tests, tests 2 to 4 and 9, and
    `workflow.cancel-reaches-llm-test`, the project test of a cancelled run. Two event-stream namespaces do not load
    under babashka (`java.lang.management`). The rest give 826 tests, 6218 passing, 1 failure and 5 errors. With
    main's files for this PR's six source files, the same six tests fail (`acquire-worker-lease!-skips-locked-slot`
    and two `next-id!` tests in `snowflake-test`, `fleet-sink-test`, and two `heartbeat-scheduler-cleanup-test`
    tests, all in event-stream), as do tests 2, 3, 5, 6 and 8 to 10, and test 1's namespace does not load. Tests 4
    and 7 pass, since main leaves the record proposed and keeps the write's reason too, and so do test 10's selector
    tests, which check what main did. The six pass on the JVM.
14. On the JVM: `poly check` OK. The same 130 brick namespaces give 853 tests, 6297 assertions, 0 failures and 0
    errors. Tests 2 to 4 and 9 give 4 tests, 35 assertions, 0 failures and 0 errors.

## Deployment Plan

No migration.

## Security Considerations

An interrupt is how a run is cancelled. With this PR, an event publication that a cancelled thread starts completes
instead of failing at its first write, and the interrupt is kept. The one caller that decides control flow on that
write, the gate decision, refuses when the thread was interrupted before or during the publication, so a cancelled run
stops at a gate as it did on main, and in one window more (Changes 3.3). An `InterruptedException` that a sink or
subscriber throws, directly or as a cause, now leaves the publishing thread interrupted, including one that came from
another thread (Known Limits 8). Each event file's contents and location are unchanged, and every other
file-durability caller behaves on an interrupted thread as on main.

## Known Limits

1. An interrupt that arrives during the publication still closes the channel and fails it, and that event has no
   file, as on main. This is an interrupt during I/O, and it is not worked around. When it arrives after the rename,
   the event's file already holds the new bytes although the sink reports a failure, as with any failure of the final
   force on main.
2. Every file-durability writer other than the event sink's publication still fails on an interrupted thread, as on
   main: `publish-bytes!` itself, `write-new-text!`, `write-temporary-bytes!`, `confirm!` and `sync-ancestry!`, and
   ledger-store's per-key `FileChannel.lock`, which every ledger record write takes before its `publish-bytes!`. The
   hold-off is not in `publish-bytes!` because there a cancelled thread would advance an effect-transaction record's
   state (Motivation 3).
3. An event publication on a slow or stalled filesystem is no longer cut short by a pending interrupt. On main it
   failed at once. An interrupt during the publication still ends it at the next channel call.
4. During the publication, the rename callback and the ancestry check do not see a pending interrupt. Neither reads
   it.
5. The current-profile journal (`commit-journal/commit!`, `journal-owner/acquire!`) still refuses on an interrupted
   thread, by design. No production code outside event-stream creates current-profile streams.
6. Other code that clears and sets the flag by hand rather than through `holding-interrupt` includes checkpoint-store
   (twice), pipeline-run-store's `store`, phase-opsv's `effect-authority`, agent-environment-kubernetes
   (`enforcement`, `check-pod`), agent's `artifact-session`, effect-transaction's `guarded-commit/deliver!` and the
   ETL runner. This PR leaves them as they are.
7. An interrupt that arrives after `emit-phase-decision!`'s second check, before the DAG handoff and the transition,
   is not seen at that gate. On main, one that arrived after the channel's last call was not seen either. The second
   check also relies on the flag surviving the rest of the publication. Core now sets it for an
   `InterruptedException` that a sink or subscriber throws, directly or as a cause. A sink or subscriber that catches
   one itself without setting the flag again would still hide it, as from any later check, and so would event-stream's
   `sinks.factory/multi-sink`, which catches each member's exception; no sink in the tree throws one into it. This PR
   does not audit every sink and subscriber for that. The fleet sink sets the flag again itself. If the log call in
   either catch throws, that exception propagates, as on main, and the interrupt is not set.
8. Core cannot tell whose interrupt an `InterruptedException` cause records. A subscriber that derefs a future whose
   task was interrupted gets an `ExecutionException` with an `InterruptedException` cause, and core then interrupts
   the publishing thread, though nothing cancelled it. A gate decision on that thread is refused, and a `replay!` on
   the web dashboard's event-file watcher thread (`layout-tail/start!`) leaves the flag set, so the watcher's next
   sleep throws and the watcher stops. A read of each callback passed to a production `subscribe!` call found none
   that derefs a future or waits on another thread's work; the functions they call were not all read.
   Current-profile delivery (`boundary.delivery/invoke!`) already treats an `InterruptedException` cause as an
   interrupt of its own thread.

## Related Issues/PRs

Part of a stack of 27 PRs that replaces PR #2263 (`fix/pr-monitor-cli-wiring`), which was over the 600-line PR budget.
This PR was added to the stack while PR 4f was in review: tracing PR 4f's interrupt handling found the lost event
files. It branches from main and fixes them in the sink that writes them, so PR 4f carries no known limit about
events.

1. PR 4f, `fix/pr-fix-bounded-git`: run-bounded kills its child on an interrupt and returns the interrupt as data
   (#3303). It depends on this PR.
2. PR 4i, `fix/pr-fix-git-deadline`: the fix path's local git calls run with a deadline (#3309), stacked on PR 4f.
3. `workflow.checkpoint-store/record-spec-path!` and `persist-execution-state!` hold off a pending interrupt the same
   way.

## Checklist

- [x] The interrupt tests pass on the JVM and under babashka; all 18 mutants are killed.
- [x] Stratum lint, clj-kondo, poly check, commit and PR budgets pass
- [ ] Copilot review comments answered
