<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(execution-grant): preserve cancellation through the authority store

Superseded on 2026-12-11. The two catch clauses this change added could not
run, and its Motivation is wrong: the interrupt flag was never lost. They
were removed again. See
`2026-12-11-fix-execution-grant-drop-unreachable-interrupt-catch.md`.

## Overview

The local authority store now lets an `InterruptedException` through. The
publish and read paths restore the thread's interrupt flag and rethrow it,
instead of reporting it as an ordinary write or read failure.

## Motivation

`store-publication/publish-with-exception-handling!` and
`store-read/read-record` each ended in `(catch Exception _ (on-error))`. An
interrupt during authority I/O therefore came back as a store failure, and
catching it cleared the thread's interrupt flag. A cancelled caller kept
running and could retry the I/O. The phase-opsv boundary already preserves
interrupts this way.

## Changes in Detail

1. `store_publication.clj`: a `catch InterruptedException` before the
   generic catch sets the interrupt flag again and rethrows. The temp file
   is still deleted in `finally`.
2. `store_read.clj`: the same catch before the generic one.
3. `interrupt_test.clj` (new): each path, with the durability write or the
   read made to throw `InterruptedException`, rethrows it and leaves the
   interrupt flag set. The flag is read before any assertion runs, since
   `clojure.test/is` can clear a pending interrupt.

Both catch clauses extend existing plain `try` forms. Converting them to
`try+` would change what `catch Exception` matches: under slingshot it no
longer catches an `ex-info`.

## Testing Plan

`execution-grant` tests on the branch merged with main: 93 tests, 725
assertions, no failures.

## Deployment Plan

No configuration or data change. Ships with the next release.

## Related Issues/PRs

None.

## Checklist

- [x] Interrupts rethrown with the flag restored on both store paths
- [x] Regression test per path
