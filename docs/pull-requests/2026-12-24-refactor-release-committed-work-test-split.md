<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(phase-software-factory): move the committed-work test's git fixtures within the layer budget

## Overview

`release_committed_work_test.clj` uses 4 layers, over the budget of 3 (rule 210, SL003). The pre-commit stratum
lint checks test files too, and its autofix cannot clear SL003, so it refuses any commit that changes this file.
This PR moves the file's three git fixtures into a support namespace, which brings it to 3 layers. Tests and
fixtures move only; no test changes what it checks.

The governed-mode stack needs this. #3275 makes a governed release read implement's recorded files from the
capsule's checkout. That PR then has to change this file's `failing-diff` stub so it serves that read.

## Layer

Tests only, in `phase-software-factory`. Depends on nothing open.

## Motivation

A change to this test file cannot be committed until the file fits the layer budget.

## Changes in Detail

1. New `release-committed-work-support`, holding `git!` (layer 0), `commit-file!` (1) and `with-task-branch` (2),
   moved unchanged.
2. `release-committed-work-test` drops the three and refers `git!` and `with-task-branch` from the support
   namespace, so the tests that call them are unchanged. With `with-task-branch` outside the file, its tests drop
   from layer 3 to layer 1. The stratum autofix relabels them and regroups the file's tests by layer, which
   reorders them.
3. `release-checking-commits-test` used `git!` and `commit-file!` from `release-committed-work-test` (alias
   `committed`). It now calls them through the support namespace (alias `support`). It keeps `committed` for the
   other helpers it uses. The autofix lowers that file's labels by one layer for `with-base-repo`,
   `release-from` and its tests: it computes them from the same-file definitions they use, and the old labels
   were one higher than that.

## Behavior Changes

None. Every test runs the same code with the same assertions.

## Known Limits

1. `release-checking-commits-test` still requires a test namespace (`release-committed-work-test`) for its other
   helpers, as before.

## Testing Plan

### Checks

1. A script compared each top-level form with the original, ignoring stratum tags: all 28 match across the test
   and the support namespace, with none added or missing.
2. `bb lint:stratum-files` passes for the three files; `clj-kondo` reports no errors or warnings.
3. On the JVM, the 7 `release*-test` namespaces of `phase-software-factory`: 83 tests, 411 assertions,
   0 failures. Main gives the same counts.

## Size

`bb pr-budget`: 265/600. The largest commit, the move, is 179 lines; most of that is the autofix's regrouping.

## Deployment Plan

None; tests only.

## Related Issues/PRs

1. #3275: changes `failing-diff` in this file after this merges, through main.
2. #3281: the same kind of split for `gate/format.clj`.

## Checklist

1. [x] Moves only; every form matches the original (Checks 1).
2. [x] Every changed file is within the layer budget.
3. [x] The release tests pass on the JVM with main's counts.
