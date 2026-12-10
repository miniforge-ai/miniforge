<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test: Journal ledger across processes and after a killed writer

## Overview

For issue #2506. Tests only: a second JVM writes the same journal ledger as the test's own, and a
writer is killed while writing. PR #2632 recorded both as untested (its limit 5).

## Layer

Project integration tests for the infrastructure layer (`ledger.journal`), in
`projects/agent-environments/test`, run by `bb test:integration` locally and in CI.

Base branch: `main`. Builds on PR #2632 (merged).

## Motivation

The journal store's claims across processes rest on two mechanisms: writers serialize on a file
lock per key, and a record is published by hard link, which fails if the file exists. Its claim
after a crash rests on the publish order: bytes forced, link made, directory synced, then the
write acknowledged. PR #2632's tests ran in one JVM, so none of that was shown with a second
process or a process that dies mid-write.

## Changes in Detail

1. `journal_ledger_writer`, the child process, driven over stdin and stdout like the file
   ledger's writer. `bump` makes half its changes, reports their tally, waits for a line, then
   makes the rest. `loop` changes the key until it is killed. Each change names its writer, and a
   tally reports how many changes landed and the reason for every failure other than a lost race.
2. `journal_ledger_process_test`:
   1. Two processes, 200 changes each to one key through separate stores. Both finish half
      their changes before either starts the rest. The chain holds exactly the acknowledged
      changes, revisions run from 1 with no gap, the count matches, and the writers
      interleave.
   2. A writer killed (SIGKILL) at an arbitrary point in its loop, once it has 20 records and
      has published the first revision the test found missing by name after that, so it is
      still writing. It is alive until the kill and exits with status 137. A fresh store reads
      the whole chain with contiguous revisions, reaching at least that revision, and the next
      write appends, which shows the killed process's lock was released.
3. `file_ledger_processes` takes the writer namespace as an argument, and its process steps are
   public, so both ledgers' process tests share one way to start, step, time out and kill a
   writer.

## Design Notes

Every read from the child is bounded by the helpers' step timeout, and a writer still running
when its exit is awaited is killed and reported as timed out. The test's own writes run under the
same timeout, so a child that stalls holding the key's lock fails the test, and killing it in the
test's cleanup releases the lock.

The half-way barrier is what makes interleaving certain rather than likely: every first-half
change of both writers precedes every second-half change, and each half holds changes by both,
so the history alternates writer at least twice.

## Review Findings

Copilot's first review found three issues, all fixed:

1. The tests take about 14 seconds and sat in the component's test root, which rule 310
   reserves for tests under 100 ms. They moved to the project's integration tests.
2. A child that outlived its wait made the test block on reading its output forever. Reads now
   go through the shared helpers, which time out.
3. A single go signal did not guarantee the writers overlap. The half-way barrier does.

Its second review found two more, both fixed:

1. The test's own writes had no deadline, so a child stalled while holding the lock would hang
   the suite. They run under the step timeout now.
2. Counting only acknowledged changes dropped every failure, so an unexpected
   `ledger-unavailable` would shrink both totals and still pass. Each tally lists the failures
   other than lost races, and the test requires none from either writer.

Its third review summary asked for a closer look at whether the kill test could pass without
killing a writer still at work. It could: a child that stopped writing at record 20 and was still
shutting down passed. The test now waits for one more record before it kills, and checks the
child is alive and exits by SIGKILL.

Its fourth review found two gaps in that: counting records from a listing taken during a write
could land on a revision already published, and recovery was checked only against revision 20.
The test now finds the next missing revision by name, waits for it, and requires the recovered
chain to reach it. Its fifth review asked for that search to have a deadline too, so a writer that
kept ahead of it could not keep the test from reaching its cleanup; it gives up after 10 seconds
and the rest of the scenario is skipped, with the test failed.

## Not in This PR

1. Power loss. A killed process leaves its written pages to the operating system, so this does
   not show that the directory sync makes a record survive a machine crash.
2. Filesystems other than the local one the tests run on, such as network filesystems.

## Testing Plan

1. Both tests pass in repeated runs, about 13 seconds for both, most of it JVM start-up. The
   file ledger's process test passes over the shared helpers.
2. With the child's writer stopping on its own at record 20, the kill test fails 4 assertions.
3. With the child's store refusing about one write in 37 as ledger-unavailable, the race test
   fails on the child's reported failures.
4. With the per-key lock and the create-only link both removed from the record publish, so the
   child process replaces files under a race, the race test fails 3 assertions. The mutated
   source was loaded by the child only, since the test's own JVM had already loaded it.

## Deployment Plan

Nothing deploys. Tests only.

## Related Issues/PRs

Issue #2506 (agency rows); parent tracker issue #2439. Follows PR #2632.

## Checklist

- [x] Second-process and killed-writer tests for the journal ledger
- [ ] CI green, Copilot threads resolved, squash-merged
