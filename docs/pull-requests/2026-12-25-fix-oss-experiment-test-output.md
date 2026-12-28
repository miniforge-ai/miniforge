<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test(tasks): the experiment test keeps its expected failure off the console

**Branch:** `fix/oss-experiment-test-output`
**Base:** `main`

## Overview

One development test runs a small suite that is meant to fail, and printed that
suite's output. Miniforge's verify phase counted the printed failure as one of the
development suite's own. The test now captures the output.

## Motivation

`oss-experiment-test` runs the experiment task twice, on a baseline that fails one
test and on a candidate that passes. The task prints what each run printed, so the
development suite's output held `1 failures, 0 errors.` and, at its end, its own
`0 failures, 0 errors.`

Verify adds up every such line, because a Polylith run prints one per namespace. A
miniforge run whose spec sets `bb test && bb test:dev` as its test command
therefore failed verify twice on a test named `improvement`, which is in no source
file it could fix, while all 163 development tests passed.

Verify cannot settle this from the output. Two suites run one after the other, the
first with a failure, print the same text, and some test commands exit 0 when a test
fails. The test that prints is the place to fix it.

## Changes in Detail

1. `real-variant-processes-write-bound-receipts-for-a-production-improvement` runs
   the experiment inside `with-out-str`. The task still prints the output when it is
   run on its own, and the test still checks each run's exit code and counts.

## Testing Plan

1. `oss-experiment-test` passes on the JVM, and its output holds one summary line and
   no `FAIL in` header.

## Deployment Plan

Merge normally. Only a test changes.

## Related Issues/PRs

None.

## Checklist

- [x] Adversarial review of the diff
- [x] Rules review against `standards/miniforge`
- [x] Tests for every changed behavior
- [ ] CI green
- [ ] Copilot review answered
