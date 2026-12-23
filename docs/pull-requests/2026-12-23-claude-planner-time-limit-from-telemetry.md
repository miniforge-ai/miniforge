<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(planner): raise the planner's time ceiling to 1200s, from session data

## Overview

The planner's main-turn progress monitor now allows 1200s instead of 600s.
The monitor applies to a streamed call to a streaming CLI backend, such as
Claude Code, which is the call every dogfood plan phase makes. Other calls
have their own limits, which this PR does not change: a buffered CLI call,
made with no chunk callback, is bounded by `:exec :default-timeout-ms`
(600s), and an HTTP backend by `:http :idle-timeout-ms`. The stream
line timeout (420s with no output line) is unchanged; it catches
a planner whose CLI goes silent. The ceiling is a backstop for a planner
that keeps writing but never finishes. The reviewer's ceiling was raised to
1200s on the same evidence; this applies the change to the planner.

## Motivation

A dogfood run on a Linux host failed in its plan phase with "Plan has no
steps". The planner had explored the repository and was writing its plan
with a `Write` of `.miniforge/plan.edn` when the 600s ceiling cut it, in the
middle of the tool call. The submission retry then had 120s to rebuild the
whole plan, since none of it had been written, and was cut while it was
still thinking. The run ended after 12 minutes with no plan.

The question is whether the 600s ceiling ever caught a hung planner. The
session data says it did not.

1. Data: the agent CLI stream dumps of 106 dogfood runs from 2026-12-04 to
   2026-12-23. In every workflow the planner makes the first LLM call
   (the explore phase that precedes it in canonical runs makes none), so
   each run's first agent session is its planner. One resumed run is left
   out, because its first session is not a planner.
2. 101 planner sessions completed: median 301s, 95th percentile 540s,
   longest 588s. The tail sits just under the ceiling.
3. 2 sessions reached the 600s ceiling. Both were still writing when they
   were cut: one was streaming text after it had written its plan, so its
   run went on; the other was streaming the plan `Write` and its run failed.
4. 1 session ended at its turn cap, and 2 ended within a minute without a
   result.
5. The stream line timeout never fired in the same runs' events, so no
   planner went silent.

## Changes in Detail

1. `components/agent/resources/prompts/planner.edn`: the main-turn
   `:max-total-ms` goes from 600000 to 1200000. The comment says which
   timer catches a silent planner, that only a streamed call applies the
   monitor, and what the session data showed. A
   later comment that called 600s the current limit now says it was the
   limit at the time.
2. `components/agent/test/ai/miniforge/agent/planner_test.clj`: the floor
   `min-total-budget-ms` goes from 600000 to 1200000, so the test fails if
   the ceiling drops back to 600s. The test now passes `:on-chunk`, so it
   checks the options of the streamed call, the one that applies the
   monitor, and fails if the planner makes a buffered call instead.

## Testing Plan

1. `ai.miniforge.agent.planner-test`: 22 tests, 146 assertions, all pass.
2. With the main-turn `:max-total-ms` set back to 600000, the test
   `planner-progress-monitor-thresholds-loaded-test` fails.
3. With `:on-chunk` taken out of that test's context, the planner makes the
   buffered call and the test fails.

## Deployment Plan

None. A streamed CLI planner that runs past 600s now has until 1200s instead
of being cut at 600s; one still writing at 1200s is cut there. The ceiling
bounds the CLI's output: once that ends, the client still waits up to
`:stream :process-join-timeout-ms` (600s, unchanged) for the process to
exit. A buffered planner call keeps its 600s exec timeout. At most, a planner that keeps
writing and never finishes now runs 10 more minutes before it is cut.

## Related Issues/PRs

1. The reviewer change on the same evidence: its ceiling went from 600s to
   1200s.
2. Not in this PR: the submission retry's 120s ceiling. The retry assumes
   the main turn already wrote its plan out as prose; when the main turn is
   cut in the middle of its plan `Write`, the retry has to rebuild the plan
   and 120s is not enough. With the main turn no longer cut at 600s, that
   case should not arise. The retry's ceiling can be revisited if it does.

## Checklist

- [x] Change is limited to one config value and its test floor
- [x] Test fails on the old value and passes on the new one
- [x] No change to the stream line timeout or the submission retry
