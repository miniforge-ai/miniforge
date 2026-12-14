<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(pr-train): mark each PR merging once under concurrent merge-next

## Overview

`merge-next` could mark the same PR merging for two callers at once. It
now chooses and marks the next ready PR in one atomic update. A new arity
marks the next PR only when it is the PR the caller expects.

## Layer

Domain: the in-memory PR train manager in `components/pr-train`.

## Motivation

`merge-next` read the train from the atom, chose the first ready PR,
marked it merging, and wrote the train back with `swap! assoc`. Two calls
that both read before either wrote chose the same PR, and both returned
it. An adapter that acts on each result would then merge that PR twice.

Callers run concurrently. The web dashboard handles each Merge Next click
on its own request thread, and the TUI calls `merge-next` from its effect
handler.

The dashboard also needs a guarded form. It shows the operator which PR
Merge Next will mark. If a different PR is next by the time the request
runs, it should mark nothing. Checking first and then calling `merge-next`
leaves a gap between the two steps.

## Changes in Detail

- `core.clj`:
  - `mark-next-merging` is a pure update of the trains map. It marks the
    next ready PR merging when `accept?` holds for that PR's number.
  - `merge-result` reads the marked PR and the new train from the
    `[before after]` pair that `swap-vals!` returns. It returns nil when
    the train did not change.
  - `merge-next` runs `mark-next-merging` inside `swap-vals!`. The
    two-argument form accepts any PR. The new three-argument form accepts
    only `expected-pr`.
  - The protocol declares both arities.
- `interface.clj`: `merge-next` gains the `expected-pr` arity.
- `merge_operations_test.clj`: the expected-PR cases, and three races of
  16 threads on fresh trains, 50 times each.

## Testing Plan

- pr-train merge, control, event-stream and query tests: 22 tests,
  238 assertions, 0 failures.
- A scratch script raced 16 threads calling the two-argument
  `merge-next` on fresh trains, 50 times per case:

  | Case | main | This branch |
  |---|---|---|
  | Linked train of 2 PRs | PR 100 marked more than once in 41 of 50 | Once in 50 of 50 |
  | 3 independent PRs | Some PR marked more than once in 44 of 50 | Each once in 50 of 50 |

- `bb pre-commit` passed. Commit budget: 119 lines.

## Deployment Plan

No migration or configuration change. The two-argument `merge-next`
keeps its meaning and return value.

## What remains

The manager's other mutators still read a train and then write it back
with `swap! assoc`:

- `add-pr`, `remove-pr`, `link-prs` and `link-prs-from-dag`.
- `sync-pr-status`, `update-pr-status` and `update-pr-ci-status`.
- `complete-merge`, `fail-merge`, `pause-train`, `resume-train` and
  `abandon-train`.
- `rollback`, `execute-rollback-step` and `complete-rollback`.

If one of them runs at the same time as `merge-next`, its write can
replace the train `merge-next` wrote. The merging mark is then lost.
Moving each of them onto one atomic update is a separate change, as
each has its own return value and events.

## Related Issues/PRs

A follow-up has the dashboard's Merge Next call the `expected-pr` arity
in place of its own check.

## Checklist

- [x] `merge-next` chooses and marks the PR in one atomic update
- [x] `expected-pr` arity
- [x] Race tests pass here; the same races fail on main
- [x] `bb pre-commit` passed
