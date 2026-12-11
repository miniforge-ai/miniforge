<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(reviewer): raise the reviewer's time ceiling to 1200s, from session data

## Overview

The reviewer's progress monitor now allows 1200s per review instead of
600s. The reviewer builds the monitor once per review, so the ceiling
covers every LLM call in it: each session of a split review and the
enumeration retry. The stream line timeout (420s with no output line) is
unchanged; it catches a reviewer whose CLI goes silent. The ceiling is a
backstop for a reviewer that keeps writing but never finishes.

## Motivation

Dogfood runs on a Linux host lost reviews to the 600s ceiling. Run 62 lost
a task that had passed verify: two reviews of the same commit in a row were
cut, which ends the task. The question was whether the ceiling ever caught
a real hang. The run data says it did not.

1. Data: the event logs of every workflow from 2026-12-04 to
   2026-12-11 (69 review phases), and the 62 reviewer sessions in the
   agent CLI's transcripts for the same period.
2. The 600s ceiling cut 4 of the 69 reviews. Each cut came in a turn of
   30,000 to 32,000 output tokens, so none was hung. Two of them ended a
   turn at the 32,000-token output cap after about 537s. The agent CLI
   then asked the model to continue, and the ceiling cut that next turn.
3. Nine other review phases ran past 600s and each reached a verdict
   (8 changes requested, 1 rejected). The reviewer finished inside the
   ceiling, and the phase's own checks ran after it.
4. The stream line timeout never fired. No event carries an
   `Adaptive timeout` of type `stream-idle`, so no reviewer went silent.
5. Length of the 62 reviewer sessions: median 306s, 90th percentile
   524s, 95th percentile 538s, longest 598s. Six sessions ran 530s or
   more.
6. Output arrives at about 60 tokens per second, so one turn at the cap
   takes about 540s. A review that reaches the cap cannot finish within
   600s. 1200s fits two turns at the cap.

## How this PR was made

The session data was read from the transcripts and event logs on the
dogfood host. The change is two values and their comments.

## Changes in Detail

1. `components/agent/resources/prompts/reviewer.edn`: `:max-total-ms`
   goes from 600000 to 1200000. The comment says which timer catches a
   silent reviewer and why 600s was too short.
2. `components/agent/test/ai/miniforge/agent/reviewer_test.clj`: the
   floor `min-total-budget-ms` goes from 600000 to 1200000, so the test
   fails if the ceiling drops back below the value the data supports.

## Testing Plan

1. `ai.miniforge.agent.reviewer-test`: 38 tests, 174 assertions, all
   pass.
2. With `:max-total-ms` set back to 600000, the test
   `reviewer-progress-monitor-thresholds-loaded-test` fails.

## Deployment Plan

None. A review that runs past 600s now finishes instead of being cut.
At most, a review that never finishes now runs 10 more minutes before
it is cut.

## Related Issues/PRs

1. Finding 80 from the Linux dogfood loop: the 600s ceiling cut
   reviewers that were still writing.
2. Not in this PR: reviewer turns that think up to the 32,000-token
   output cap. Those turns are why sessions run this long.
3. Not in this PR: the stagnation threshold cannot fire while the
   stream's keepalive thread runs. The keepalive refreshes it every third
   of the threshold (60s for the reviewer) while the reader thread is
   alive. It never fired in the data above.

## Checklist

- [x] Change is limited to one config value and its test floor
- [x] Test fails on the old value and passes on the new one
- [x] No change to the stagnation threshold or the stream line timeout
