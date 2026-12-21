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

1. `core.clj`: `at-once`. Each caller counts down a latch and waits for
   it, so all of them start together. The results share one deadline. The
   callers are cancelled when it returns, which interrupts any still
   running.
2. `interface.clj`: `at-once`, with its docstring.

### Decisions

1. **A caller that throws makes `at-once` throw.** `run` already fails a
   check that throws, so one broken caller fails only its own check.
2. **Plain `try`.** The component has no slingshot dependency, and this
   `try` only has a `finally` (rule 211, case 1).

## Testing Plan

1. Three tests in `interface_test.clj`:
   1. Callers that each wait for all the others all see the others, and
      their results keep their order.
   2. A caller that never returns gives nil after the deadline and is
      interrupted.
   3. A caller that throws makes `at-once` throw an `ExecutionException`.
2. Dropping the cancel fails test 1.2. The start latch only tightens the
   timing, so no test pins it. Neither does any test pin that the callers
   share one deadline rather than each having its own.

## Deployment Plan

No configuration. Merge before #3209, which then drops these lines from
its diff.

## Related Issues/PRs

1. #3209: the publication storage fixture, which uses this.
2. #2734: the issue the fixtures are part of.

## Checklist

- [x] Added or updated tests.
