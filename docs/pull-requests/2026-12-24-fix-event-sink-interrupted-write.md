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
that arrives during the publication still fails it (Known Limits 1).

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

## Changes in Detail

1. `resource-cleanup`:
   1. `holding-interrupt` (new in `boundary.operations`, exported from the interface) calls `f` with the thread's
      pending interrupt cleared, and sets it again in a `finally` when it was set on entry. An interrupt that arrives
      while `f` runs sets the flag itself, and the `finally` leaves it set. It uses slingshot's `try+` (rule 211) and
      catches nothing.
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
3. What runs with the flag cleared: the publication only, which is `publish-bytes!`'s channel writes and forces, the
   rename (`Files/move`) and the ancestry check's directory forces. None of them reads the flag: file-durability's
   `io`, `channel` and `ancestry` and the sink call neither `isInterrupted` nor `Thread/interrupted`. The event's
   directory, its temporary file and the removal of the temporary after a failure are made outside the hold-off; none
   of them uses a channel.
4. Each `publish-bytes!` call opens its own channel and closes it before returning, so an interrupt cannot close a
   channel that a later event would use.
5. An interrupt that arrives after the publication's last channel call (the final force) leaves the publication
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
   3. On an interrupted thread whose rename fails for another reason (a non-empty directory occupies the event's
      file name), the sink throws and prints "Event sink write failed", the thread is still interrupted, the
      occupying directory is left as it was, and no temporary file is left.
3. `phase.interrupted-telemetry-integration-test/a-failed-phase-on-an-interrupted-thread-writes-its-event-files-test`
   (projects/miniforge, new): on an interrupted thread, `emit-agent-completed!` and `emit-phase-milestone!` with a
   failure outcome publish through a stream whose only sink is a file sink in a temporary directory. Both events
   have their files, matched by event id, and the thread is still interrupted afterwards.
4. `effect-transaction.interrupted-commit-integration-test/an-interrupted-guarded-commit-leaves-the-proposal-test`
   (projects/miniforge, new): a guarded commit of a record kept for an owner store, whose admission interrupts the
   thread before the claim is written, returns a `:fault` anomaly, the stored record is still the proposal, the
   effect is not sent, and the thread is still interrupted. That is main's behaviour, and this PR leaves it. With the
   hold-off put in `publish-bytes!` instead (that version of file-durability's `io.clj` first on the classpath), the
   test fails 3 assertions: the effect ends `:failed`.
5. Placement (polylith.mdc): tests 2 to 4 write real files and force them to disk, and they stay in
   projects/miniforge/test, beside the other real-file publication tests. On the JVM, their first runs, the runs a
   suite makes, took 153.1, 83.8 and 106.9 ms; repeated in the same JVM, 35 to 76, 46 to 49 and 57 to 95 ms. Two
   earlier first runs of test 3 took 182.8 and 155.6 ms.
6. Mutants, run under babashka by putting a changed source file first on the classpath. M1 to M4 and M6 change
   `holding-interrupt` in resource-cleanup's `operations.clj`; M5 changes the sink:
   1. M1: the flag is read with `isInterrupted` instead of being cleared.
   2. M2: the `finally` does not set the flag again.
   3. M3: the `finally` sets the flag whether or not it was set.
   4. M4: the `finally` clears the flag.
   5. M5: `publish-durably!` calls `publish-bytes!` without `holding-interrupt`.
   6. M6: the flag is set again only when `f` returns, not when it throws.

   All six are killed. Test 2 kills M1 to M5, and test 3 kills M1, M2, M4 and M5. resource-cleanup's
   `interrupt-cleanup-test`, which holds test 1, kills all but M5, which does not change resource-cleanup. Only it
   kills M6: the sink's publication returns a failure as an anomaly rather than throwing. Test 4 passes against every
   mutant. With main's sink first on the classpath, test 2 fails 1 assertion and test 3 fails 2; tests 1 and 4 pass.
7. Under babashka, the test namespaces of resource-cleanup, file-durability, event-stream and phase, with tests 2 to
   4: 123 of 125 load (event-stream's `archive-test` and `manifest-test` need `ManagementFactory`, which babashka
   lacks). 725 tests, 5740 passing, 1 failure, 5 errors. The failing tests are
   `acquire-worker-lease!-skips-locked-slot`, `fleet-sink-test`, both `next-id!` tests,
   `cleanup-failure-preserves-fatal-priority-and-ordinary-cause` and
   `stop-failures-use-the-same-fatal-and-structured-cleanup-policy`. They fail the same way with main's sink and
   resource-cleanup first on the classpath, and they pass on the JVM (item 8). That run also fails tests 2 and 3, and
   test 1's namespace does not load in it.
8. On the JVM, the 122 brick test namespaces of resource-cleanup, file-durability, event-stream and phase: 754 tests,
   5840 assertions. Tests 2 to 4, through `-M:test:integration`: 3 tests, 19 assertions. No failures or errors.

## Deployment Plan

No migration.

## Security Considerations

An interrupt is how a run is cancelled. With this PR, an event publication that a cancelled thread starts completes
instead of failing at its first write, and the interrupt is kept, so the caller still sees it and stops. Only event
files change. What is written, and where, is unchanged, and every other file-durability caller behaves on an
interrupted thread as on main.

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
6. Other code still clears and sets the flag by hand rather than through `holding-interrupt`: checkpoint-store
   (twice), pipeline-run-store's `store`, phase-opsv's `effect-authority`, agent-environment-kubernetes
   (`enforcement`, `check-pod`) and the ETL runner. This PR leaves them as they are.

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

- [x] The interrupt tests pass on the JVM and under babashka; all 6 mutants are killed.
- [x] Stratum lint, clj-kondo, poly check, commit and PR budgets pass
- [ ] Copilot review comments answered
