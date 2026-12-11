<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(execution-grant): drop the unreachable interrupt catches

## Overview

PR #2570 added a `catch InterruptedException` to the local authority
store's publish and read paths. Neither clause can run. This change removes
both and replaces the stubbed tests with tests of the real behaviour.

## Motivation

PR #2570 said an interrupt during authority I/O came back as a store
failure with the thread's interrupt flag cleared. That is not what the code
does:

1. `publish-with-exception-handling!` writes through `file-durability`.
   No `InterruptedException` reaches the store, and the interrupt flag
   stays set. A publish that starts with a pending interrupt fails at the
   first write and publishes nothing. An interrupt that arrives later is
   different. `link-record!` creates the target before `sync-ancestry!`
   runs, so a failed sync returns the failure with the record in place. A
   failure result is therefore no proof that nothing was published. This
   was already so before PR #2570 and is unchanged here.
2. `read-record` reads through `Files/newInputStream`. That stream is not
   interruptible, so a pending interrupt does not stop the read. The record
   comes back and the flag stays set.
3. By reading, nothing else in either `try` body throws
   `InterruptedException`. `file-durability` catches it at its own boundary
   and restores the flag.

So the flag was never lost, and the new clauses were dead code. The tests
that came with them passed only because `with-redefs` made a callee throw
an `InterruptedException` that the real callee never throws.

## Changes in Detail

1. `store_publication.clj` and `store_read.clj`: the `catch
   InterruptedException` clauses are removed. Nothing else in either file
   changes.
2. `interrupt_test.clj`: the two stubbed tests are replaced. The new tests
   interrupt the thread for real and run the real callees:
   1. A publish started with a pending interrupt returns the failure,
      publishes nothing, and leaves the flag set. The same publish then
      succeeds on a thread that is not interrupted.
   2. A read with a pending interrupt returns the record and leaves the
      flag set.
3. The PR doc for #2570 gets a note that points here.

## Testing Plan

1. The new tests pass with the catch clauses present and with them
   removed. That is the evidence the clauses change nothing.
2. `execution-grant` tests on this branch: 114 tests, 819 assertions, no
   failures. Run on JDK 21.

## Deployment Plan

No configuration or data change. No behaviour change.

## Related Issues/PRs

PR #2570 added the clauses. Its review comment of 2026-12-04 recommended
closing it. That comment said an interrupted read raises
`ClosedByInterruptException`; the test here shows the read completes.

## Checklist

- [x] Tests run against the code with and without the clauses
- [ ] CI green on the final head
- [ ] Review threads resolved
