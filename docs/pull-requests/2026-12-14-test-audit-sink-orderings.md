<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test(audit-sink): appends at once, in every order

## Overview

This PR adds a project test that runs appends to one audit sink at once, in
every order of their store and ledger calls. With failed ledger writes it
tries many seeded random orders. API surface class 1: in-process protocols.

## Motivation

The append's recovery from a failed claim (#2799) was checked by a script
outside the repository. Copilot's review of #2799 said it could not inspect
that script. A later change to the append could also break the recovery with
no test to show it.

## Layer

Tests only, in the opt-in `agent-environments` project, whose tests may run
longer than a component's.

## Changes in Detail

1. `turns.clj`: threads that stop before each store or ledger call. A
   function picks which goes next, so an order can be repeated. The nth
   ledger write can fail three ways: not made, made with its answer lost,
   or made late.
2. `append_orderings.clj`: what a run left wrong. Each caller does as its
   answer says, `append-unknown` included. Then each record must be stored
   once, in one chain. Each receipt must name its own record's entry as
   soon as it is given, or after the next append where the answer says so.
   An `append-unknown` without a whole receipt is wrong, as its caller could
   not act on it. The next append takes turns with the writes still to come.
3. `append_orderings_test.clj`:
   1. Two appends, no failure, in every order: 2,330 of them.
   2. One append with a failed write, in every order. A write made late has
      12 of them: it falls before, during or after the next append.
   3. Two appends with one failed write: each of the first four writes, each
      of the three ways, in 150 random orders.
   4. Three appends with two different failed writes, in 1,000 random orders.

### Decisions

1. A failure names the seed, which gives the same order again.
2. CI does not run every order with failed writes. The script needed
   395,426 of them, about half an hour. The comment at the end of
   `append_orderings.clj` runs them for one fault.

## Testing Plan

1. Four tests over 2,330 orders without a failure, 1,828 with one failed write, and
   1,000 with two. Each record is stored once in all of them.
2. Nine deliberate faults in the append and its answers, each caught. Before a limit
   on the number of orders, one of them ran for half an hour without failing: a caller
   told to try again makes more orders than can be tried.

## Deployment Plan

Merge to main. No shipped code changes.

## Related Issues/PRs

1. #2734: the issue this is part of.
2. #2799: the directory adapter and the recovery this tests.

## Checklist

- [x] Added tests.
- [x] No default behavior changes.
