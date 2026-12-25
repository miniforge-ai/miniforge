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
on main (Motivation 4).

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
      decision event from a cancelled run, and the error carries workflow's text. On a current-profile stream, the
      journal refused the decision before it reached the stream, on main as now.
   2. An interrupt that arrives after the first check and before the file sink takes the flag is held off by the
      sink, so the decision is published and its file is written, and the step still refuses. One that arrives during
      the sink's channel calls fails the write, as on main (Known Limits 1), and that refusal keeps its reason.
   3. The second check also refuses where main acknowledged: when the interrupt arrives after the decision was
      written and before `publish-persisted!` returns. On a legacy stream that is after the file sink's last force,
      while the event is recorded and delivered to subscribers; on a current-profile stream, after the journal
      commit. No production code creates current-profile streams (Known Limits 5).
   4. `interrupted-publication-refuses-and-restores-the-interrupt`, an existing test, now reads the flag through the
      new `step-and-flag` helper, so a step that throws cannot leave the flag set for later tests, which the first
      check would refuse.
4. What runs with the flag cleared: the publication only, which is `publish-bytes!`'s channel writes and forces, the
   rename (`Files/move`) and the ancestry check's directory forces. None of them reads the flag: file-durability's
   `io`, `channel` and `ancestry` and the sink call neither `isInterrupted` nor `Thread/interrupted`. The event's
   directory, its temporary file and the removal of the temporary after a failure are made outside the hold-off; none
   of them uses a channel.
5. Each `publish-bytes!` call opens its own channel and closes it before returning, so an interrupt cannot close a
   channel that a later event would use.
6. An interrupt that arrives after the publication's last channel call (the final force) leaves the publication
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
   (the file's `assert-refused`: failed, neither the DAG handoff nor the transition ran, recorded failed with its
   output kept), no decision is published, the refusal's reason is `:interrupted`, and the thread is still
   interrupted.
6. `workflow.gate-decision-acknowledgment-test/interrupt-during-publication-refuses` (brick, new): the same, with a
   durable sink that interrupts the thread when it writes the decision and succeeds, as the file sink does with an
   interrupt that arrives before it takes the flag or after its last channel call. The decision is published, and the
   step still refuses with reason `:interrupted` and keeps the flag.
7. `workflow.gate-decision-acknowledgment-test/failed-write-on-an-interrupt-keeps-its-reason` (brick, new): the same,
   with a durable sink that interrupts the thread and fails, as the file sink does with an interrupt during its
   channel calls. The step refuses with the publication's reason, `:sink-write-failed`, not `:interrupted`, and keeps
   the flag. Tests 5 to 7 use stand-in sinks and need no files, and they clear the flag even when the step throws.
8. Placement (polylith.mdc): tests 2 to 4 write real files and force them to disk, and they stay in
   projects/miniforge/test, beside the other real-file publication tests. On the JVM their first runs took 173, 49 and
   100 ms, and later runs 32 to 61 ms. Tests 1 and 5 to 7 use no files and stay in their components; tests 5 and 6
   took 3 to 11 ms each under babashka.
9. Mutants, run under babashka by putting a changed source file first on the classpath:
   1. M1 to M4 and M6 change `holding-interrupt` in resource-cleanup's `operations.clj`. M1: the flag is read with
      `isInterrupted` instead of being cleared. M2: the `finally` does not set the flag again. M3: the `finally` sets
      the flag whether or not it was set. M4: the `finally` clears the flag. M6: the flag is set again only when `f`
      returns, not when it throws.
   2. M5: the sink's `publish-durably!` calls `publish-bytes!` without `holding-interrupt`.
   3. M7 to M11 change `emit-phase-decision!`. M7: neither check (main's `execution_events.clj`). M8: both checks read
      the flag with `Thread/interrupted`, which clears it. M9: no check after publication. M10: no check before it.
      M11: the second check replaces a refusal too.

   All eleven are killed. Test 2 kills M1 to M5, and test 3 kills M1, M2, M4 and M5. resource-cleanup's
   `interrupt-cleanup-test`, which holds test 1, kills M1 to M4 and M6. Only it kills M6: the sink's publication
   returns a failure as an anomaly rather than throwing. Tests 5 and 6 kill M7 (9 and 8 assertions) and M8 (1 each);
   test 6 kills M9 (8), test 5 kills M10 (1: the decision is published), and test 7 kills M11 (2). Test 4 passes
   against all of them. With main's sink first on the classpath, test 2 fails 1 assertion and test 3 fails 2; tests
   1 and 4 pass. A first check moved after the decision is built (it then takes a sequence number) is not killed.
   A one-off check outside the PR, with a real file sink behind a sink that interrupts the thread on the decision,
   gives the same refusal at head, and with M9 the step goes on to the DAG handoff and the transition.
10. Under babashka, 133 test namespaces: resource-cleanup's, file-durability's, event-stream's and phase's, workflow's
   gate, step, transition, checkpoint, operator-control and trigger tests, tests 2 to 4, and
   `workflow.cancel-reaches-llm-test`, the project test of a cancelled run. Two event-stream namespaces do not load
   under babashka (`java.lang.management`). The rest give 820 tests, 6186 passing, 1 failure and 5 errors. With main's
   files for this PR's four source files, the same six tests fail (`acquire-worker-lease!-skips-locked-slot`,
   `fleet-sink-test`, two `next-id!` tests and two resource-cleanup stop-and-cleanup tests), as do tests 2, 3, 5 and
   6, and test 1's namespace does not load; test 7 passes, as main keeps the reason too. The six pass on the JVM.
11. On the JVM: `poly check` OK. The same 129 brick namespaces give 848 tests, 6277 assertions, 0 failures and 0
    errors. Tests 2 to 4 give 3 tests, 23 assertions, 0 failures and 0 errors.

## Deployment Plan

No migration.

## Security Considerations

An interrupt is how a run is cancelled. With this PR, an event publication that a cancelled thread starts completes
instead of failing at its first write, and the interrupt is kept. The one caller that decides control flow on that
write, the gate decision, refuses when the thread was interrupted before or during the publication, so a cancelled run
stops at a gate as it did on main, and in one window more (Changes 3.3). Each event file's contents and location are
unchanged, and every other file-durability caller behaves on an interrupted thread as on main.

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
   check also relies on the flag surviving the rest of the publication: a sink or subscriber that consumed an
   interrupt without setting it again would hide it, as it would from any later check. The fleet sink sets an
   interrupt again; this PR does not audit every subscriber for this.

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

- [x] The interrupt tests pass on the JVM and under babashka; all 11 mutants are killed.
- [x] Stratum lint, clj-kondo, poly check, commit and PR budgets pass
- [ ] Copilot review comments answered
