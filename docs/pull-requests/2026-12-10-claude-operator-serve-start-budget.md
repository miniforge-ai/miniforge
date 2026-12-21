<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test(cli): operator serve test waits up to 30 seconds for the consumer

## Overview

`operator_serve_test` polls with `eventually`, which gave its predicate
500 checks 10 ms apart, about 5 seconds. On a loaded machine a serve takes
longer than that to start its operator consumer, so
`serve-consumes-with-its-real-consumer-test` failed its first wait while
every later assertion in the test passed. `eventually` now waits up to 30
seconds against a deadline. A check that holds returns at once, so passing
runs take no longer.

## Motivation

Dogfood run 51 (policy-gate-compiler) lost two verify rounds in a row to
this. The
task changed only `components/policy-pack`; verify's full suite ran beside
the other task's implementer agent on 4 CPUs, and the test failed with 56
of 57 assertions passing:

```text
FAIL in (serve-consumes-with-its-real-consumer-test) (operator_serve_test.clj:288)
expected: (eventually (fn* [] (some? (clojure.core/deref consumer-state))))
```

The later assertions that the intervention reached `:verified` and that
the server stopped with 0 passed, so the consumer did start, after the
5-second budget. The serve start path (`control/create-meta-loop-ctx!`,
`operator/start-operator-consumer!`) does not call the policy-pack
compiler, so the task's change was not the cause. The same test passed
twice on the task's commit when run alone. In this container it failed in
2 of the 9 verify records that ran it, the policy-pack task's third and
fourth verify rounds.

A tests-pass denial for a test outside the task's change also invites the
implementer to edit code outside its scope, as run 46 did for the
installer test.

## Changes in Detail

1. `bases/cli/test/ai/miniforge/cli/main/commands/operator_serve_test.clj`:
   `eventually` checks its predicate until it holds or a 30-second deadline
   passes, polling every 10 ms. The deadline is read from `System/nanoTime`,
   which a wall-clock adjustment does not move. The budget matches the test's own longest
   wait, the 30-second `deref` of the server after a stop. The docstring
   says why the budget is 30 seconds and that a passing check returns at
   once. The budget and the poll interval are named locals, since only
   `eventually` uses them.
2. The predicate is now checked before the first sleep rather than after
   it. Every call site waits for a state to be reached, so checking early
   changes no outcome.

No `deref` timeout in the file changes: none of them failed under the
contention below.

## Testing Plan

- Reproduced on `main` (7b440a0c0): the namespace pinned with `taskset` to
  one CPU shared with three busy loops fails the same assertion,
  `operator_serve_test.clj:288`, with 56 of 57 assertions passing.
- With this change, under the same contention: 10 tests and 57 assertions,
  0 failures, in three runs (the last on the `System/nanoTime` version).
- clj-kondo clean on the changed file.

## Deployment Plan

None. Test-only change.

## Related Issues/PRs

Dogfood run 51, finding 89. Finding 84 (verify's tests-pass blames a task
for failures it did not cause) is the broader issue and is still open.

Base branch: `main`.

## Checklist

- [x] Failure reproduced on `main` and passing with the change under the same load
- [x] Adversarial review and pinned-standards check
