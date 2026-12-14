<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): every agent result reports what all its calls spent

## Overview

An agent's result now holds the tokens and cost of every LLM call it made, and
says when a call left part of that unreported. Closes #2945.

## Motivation

Phase metrics and a run's totals come from these results. Where a result left
out a call or a marker, a lower bound read as a measurement:

1. The reviewer dropped both markers, `:usage-unavailable?` and
   `:cost-unavailable?`, when its review succeeded.
2. A review that rejects without naming a finding is asked for again. The second
   call's tokens, cost and markers were never reported, whether or not its answer
   was used.
3. The planner's failed second turn reported its own cost and marker, and not the
   first turn's.

Two more turned up on the way:

1. The planner's success result had no cost, though the backend reported one, so
   a run's cost read as unknown.
2. The tester dropped the cost marker, and its result for an answer that does not
   parse had no cost. The releaser reported tokens only.

## Layer

Domain: the `agent` component.

## Changes in Detail

1. `usage.clj` (new) holds the rule once.
   1. `total` adds up what some calls spent. The sum is marked when any call is.
   2. `cost-unreported?` moves here from `reviewer/combine.clj`. The
      implementer's `cost-known?` said the same thing the other way round, and
      is gone.
   3. `with-spend` writes a total into a result's metrics.
2. The reviewer totals its review and the second one. The functions that ask
   again now return the whole LLM result. Its review is nil when it is no better
   than the first.
3. The planner totals both turns on every path.
4. The tester and the releaser write their one call's total.

### Decisions

A call that used tokens and reported no cost marks the total
`:cost-unavailable?`. The workflow already read such a phase that way
(`context/merge-metrics`), so a run with one call per phase shows the same total.

## Testing Plan

1. `usage_test.clj` (new): the rule, the sum, and what the metrics show.
2. `usage_unavailable_marker_test.clj`: each agent, run with stubbed LLM calls.
   1. The reviewer with one call, with two where the second is used or not, and
      with two that do not parse.
   2. The planner with one turn, two turns, and a failed second turn.
   3. The tester and the releaser, with an answer that parses and one that does
      not.
3. `reviewer_test.clj`: a split review that succeeds keeps every split's spend. The
   test of two unparseable answers expected one call's tokens, and now expects
   both.
4. 28 mutations of the changed lines, all caught.

## Deployment Plan

Merge to main. Reported tokens and cost rise for runs where a review was asked
for again or the planner ran, because they now include that spend. The
`:max-cost-per-workflow` ceiling on a backend switch reads this cost, so it can be
reached sooner.

## Related Issues/PRs

1. #2945: the issue.
2. #2932: the same rule for a failed split review.
3. #2378: the markers.

## Checklist

- [x] Added or updated tests.
- [x] `llm_response_test.clj` is first rewritten by the layer fixer, in a commit of
      its own. Its forms are unchanged but for the `:stratum` metadata.
