<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(pr-train): make every train update atomic

## Overview

The in-memory PR train manager lost updates under concurrent calls. Two
`merge-next` calls could mark the same PR merging, and a call could
overwrite another call's change with a stale train. Each mutating method
now runs as one atomic update of the trains atom. `merge-next` also gains
an arity that marks the next PR only when it is the PR the caller
expects.

## Layer

Domain: the in-memory PR train manager in `components/pr-train`.

## Motivation

Each mutating method read a train from the atom, built the next train,
and wrote it back with `swap! assoc`. A call that read before another
call wrote then replaced that call's update. Races on fresh trains with
16 threads showed it on main:

- Two-argument `merge-next` on a linked train marked PR 100 more than
  once in 41 of 50 races. An adapter acting on each result would merge
  that PR twice.
- On three independent PRs, some PR was marked more than once in 44 of 50.

With only `merge-next` fixed, other races still failed:

- CI updates on 16 different PRs lost an update in 50 of 50 races.
- `merge-next` racing CI updates on another PR lost the merging mark in
  15 of 50.
- Adding 16 PRs at once lost PRs in 49 of 50 races.

Callers run concurrently. The web dashboard handles each request on its
own thread, and the TUI calls the manager from its effect handler.

The dashboard also needs a guarded `merge-next`. It shows the operator
which PR Merge Next will mark. If a different PR is next by the time the
request runs, it should mark nothing.

## Changes in Detail

### Commit 1: atomic merge-next, with an expected PR

- `merge-next` chooses and marks the next ready PR inside one
  `swap-vals!`.
- The new `(merge-next manager train-id expected-pr)` marks it only when
  it is `expected-pr`. The two-argument form keeps its meaning.
- The protocol and `interface.clj` declare both arities.

### Commit 2: PR status and merges

- `update-train!` runs a pure step on the current train inside `swap!`.
  It returns `[before after]` for the attempt that was written, or nil
  when the train is missing or the step returns nil.
- `merge-next`, `sync-pr-status`, `update-pr-status`,
  `update-pr-ci-status`, `complete-merge` and `fail-merge` run through
  it. `next-merging` and `merge-next-result` replace commit 1's helpers.
- `complete-merge` reads the merged PR's repo from the train before the
  update, as before.

### Commit 3: building and controlling trains

- `add-pr`, `remove-pr`, `link-prs`, `link-prs-from-dag`, `pause-train`,
  `resume-train`, `rollback`, `execute-rollback-step`,
  `complete-rollback` and `abandon-train` run through `update-train!`.
- `with-new-pr` and `without-pr` hold the old add and remove logic.
- `add-pr`'s `:pr/created` event takes the new PR's merge order from the
  updated train. The new PR is last, so its merge order is the PR count.
- `create-train` adds a fresh id, and `generate-evidence-bundle` writes
  with `assoc-in` on the current value, so both were already safe.

Return values and events are unchanged throughout.

## Testing Plan

- All 12 pr-train test namespaces: 72 tests, 692 assertions,
  0 failures.
- `merge_operations_test.clj` adds the expected-PR cases and six races.
  Each race runs 16 threads on a fresh train, 50 times:

  | Race | Without the fix | Here |
  |---|---|---|
  | `merge-next` on a linked train | Fails on main | Passes |
  | `merge-next` on independent PRs | Fails on main | Passes |
  | `merge-next` all expecting one PR | New arity in commit 1 | Passes |
  | CI updates on 16 PRs | Fails on commit 1 | Passes |
  | `merge-next` against CI updates | Fails on commit 1 | Passes |
  | `add-pr` of 16 PRs | Fails on commit 2 | Passes |

- The main figures come from a scratch script that runs the
  two-argument races against main's code.
- `bb pre-commit` passed before each commit. Commit budgets: 119, 183
  and 140 lines. `bb pr-budget`: 380 of 600 lines.

## Deployment Plan

No migration or configuration change. Return values, events and the
two-argument `merge-next` are unchanged.

## Related Issues/PRs

A follow-up has the dashboard's Merge Next call the `expected-pr` arity
in place of its own check.

## Checklist

- [x] Every mutating method is one atomic update
- [x] `expected-pr` arity for `merge-next`
- [x] Each race fails without its fix and passes here
- [x] `bb pre-commit` passed before each commit
