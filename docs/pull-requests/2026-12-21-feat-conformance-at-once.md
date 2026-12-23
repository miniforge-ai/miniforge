<!--
  Title: Miniforge.ai
  Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
  Licensed under the Apache License, Version 2.0. See LICENSE in the repo root.
-->

# PR: racing callers in a conformance check

## Overview

This PR adds `at-once` to the `conformance` interface. It calls each of a
list of functions on a thread of its own, all let go at once, and gives
their results in order. A caller that has not returned in time is
interrupted and gives nil. API surface class 1: an in-process function.

## Motivation

The publication storage fixture (#3209) races callers to store one record,
and one must win. A check that races callers needs a deadline, so that a
storage that never answers fails its check and the other checks still
run. The fixture's PR was over the PR budget with this in it.

## Layer

Domain: a function in the `conformance` component, which every fixture
uses. Nothing calls it yet.

## Changes in Detail

1. `core.clj`: `at-once`. Each caller counts down a start latch, then
   waits on a gate. Once every caller has started, the one deadline for
   all the results is set, then the gate opens. Each caller records when
   it returned, and a result that came after the deadline is nil, even
   when the collecting thread reaches it late. The callers are cancelled
   when it returns, which interrupts any still running.
2. `interface.clj`: `at-once`, with its docstring.

### Decisions

1. **A caller that throws makes `at-once` throw.** `run` already fails a
   check that throws, so one broken caller fails only its own check.
2. **The deadline begins when every caller has started, just before the
   gate opens.** A slow machine then cannot spend a caller's time before
   it runs, and no caller runs before its time has started.
3. **An interrupt does not end the wait at the gate.** It is set again
   after, so a caller cancelled there is interrupted at its own first
   blocking call. No cancel is lost outside the caller's code.
4. **The deadline is read from `System/nanoTime`.** A change to the wall
   clock cannot move it. The time left is rounded up to whole
   milliseconds, the unit `deref` takes, so no wait ends early.
5. **Plain `try`.** The component has no slingshot dependency. These
   `try`s only have a `finally` or catch an interrupt (rule 211, case 1).

## Testing Plan

1. Five tests in `interface_test.clj`:
   1. Callers that each wait for all the others all see the others, and
      their results keep their order.
   2. A caller that never returns gives nil after the deadline and is
      interrupted.
   3. A caller that throws makes `at-once` throw an `ExecutionException`.
   4. The time left is rounded up: 1 ns gives 1 ms, and 1 ms plus 1 ns
      gives 2 ms.
   5. An answer the collector reaches in time, recorded as returned after
      the deadline, gives nil. The test replaces `timed` to record it so,
      and so does not depend on when threads run.
2. Dropping the cancel fails test 1.2. Not opening the gate fails test
   1.1. Rounding down fails test 1.4. Taking every answer, as the code did
   before, fails test 1.5. No test pins the order of setting
   the deadline and opening the gate, the start latch, the wait through
   interrupts, or the monotonic clock: each only removes a timing window.
   Neither does any test pin that the callers share one deadline rather
   than each having its own.
3. Each test passed six runs in a row under babashka.

## Deployment Plan

No configuration. Merge before #3209, which then drops these lines from
its diff.

## Related Issues/PRs

1. #3209: the publication storage fixture, which uses this.
2. #2734: the issue the fixtures are part of.

## Checklist

- [x] Added or updated tests.
