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

Tests for the infrastructure layer (`ledger.journal`).

Base branch: `main`. Builds on PR #2632 (merged).

## Motivation

The journal store's claims across processes rest on two mechanisms: writers serialize on a file
lock per key, and a record is published by hard link, which fails if the file exists. Its claim
after a crash rests on the publish order: bytes forced, link made, directory synced, then the
write acknowledged. PR #2632's tests ran in one JVM, so none of that was shown with a second
process or a process that dies mid-write. Review of that PR asked for it repeatedly.

## Changes in Detail

1. `journal_peer`, a test namespace a child JVM runs with `clojure.main -m`: it signals that it
   is ready, waits for a go signal, then changes one key `n` times, or until killed when `n` is
   0, and prints how many changes the ledger acknowledged. Each change names its writer.
2. `journal_process_test`:
   1. Two processes, 200 changes each to one key through separate stores, started together. The
      chain holds exactly the acknowledged changes, revisions run from 1 with no gap, the count
      matches, and the writers interleave.
   2. A writer killed (SIGKILL) after at least 20 records, at an arbitrary point in its loop.
      A fresh store reads the whole chain with contiguous revisions, and the next write
      appends, which shows the killed process's lock was released.
3. The child JVM's classpath is built from the test's class loader chain, then
   `java.class.path`, so it works under the Polylith test runner, which loads each project in a
   class loader of its own, as well as from a REPL.

## Design Notes

The peer is started from the test JVM's own classpath and `java.home`, not the `clojure` CLI, so
the test resolves no dependencies at run time.

Both processes begin writing on one go signal, after the child has loaded, so their writes
overlap; the test asserts that they interleave rather than assuming it.

## Not in This PR

1. Power loss. A killed process leaves its written pages to the operating system, so this does
   not show that the directory sync makes a record survive a machine crash.
2. Filesystems other than the local one the tests run on, such as network filesystems.

## Testing Plan

1. Both tests pass, 3 runs of 3 in a row; together they take about 14 seconds, most of it two
   JVM start-ups.
2. With the per-key lock and the create-only link both removed from the record publish, so the
   child process replaces files under a race, the race test fails 3 assertions. The mutated source
   was loaded by the child only, since the test's own JVM had already loaded it.

## Deployment Plan

Nothing deploys. Tests only.

## Related Issues/PRs

Issue #2506 (agency rows); parent tracker issue #2439. Follows PR #2632.

## Checklist

- [x] Second-process and killed-writer tests for the journal ledger
- [ ] CI green, Copilot threads resolved, squash-merged
