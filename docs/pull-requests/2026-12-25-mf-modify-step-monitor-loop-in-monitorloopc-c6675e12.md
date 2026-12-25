<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(pr-lifecycle): the PR monitor can watch a given set of PRs

**Branch:** `mf/modify-step-monitor-loop-in-monitorloopc-c6675e12`
**Base:** `main`

## Overview

With `:pr-numbers` in its config, the PR monitor loop watches only the PRs with
those numbers. Without it, the loop watches every open PR by the given author, as
before.

This is the second of three changes. The first
([#3341](https://github.com/miniforge-ai/miniforge/pull/3341)) adds the poll by
number; the third will make the observe phase set `:pr-numbers`.

## Motivation

The observe phase starts the monitor with the author it runs as, which is the
operator's own GitHub login. The monitor then acts on every open PR of that
account, including ones other runs, other sessions or the operator opened. The
loop needs a way to be told which PRs are its own.

## Changes in Detail

1. `step-monitor-loop!` polls with `poll-prs` when the config holds
   `:pr-numbers`, and with `poll-open-prs` otherwise. What follows the poll is the
   same for both: a failed poll is retried, one that finds no open PR stops the
   loop, and every PR found gets a cycle.
2. One PR's cycle moves out of `monitor_loop.clj` into the new
   `monitor_loop_cycle.clj`. The file had eight layers and now has three, as does
   the new one.
3. `run-pr-cycle!` still keeps one PR's failure from stopping the loop. It now
   uses `try+` and catches thrown maps as well as exceptions, and logs the error
   with its PR.
4. A comment handler that throws no longer costs the PR its other new comments. The
   error is logged with its PR and comment, counts as a failed attempt, and the next
   comment is handled. Items 3 and 4 do not hold for an interrupt or a JVM error:
   those end the loop. An interrupt used to be logged as one PR's failure. A loop
   that ends by a throw is no longer marked as running, and it emits `loop-stopped`
   with the reason `:failed`; on main it does neither.
5. The cycle saves how far it has read a PR's comments after classifying the new
   ones; it used to do so before. Comments that could not be classified are read
   again at the next poll. It still saves before any comment is handled, because a
   handler pushes commits and posts replies, and must not run twice for one comment.
   For the same reason nothing is handled when the save fails: the cycle reports the
   error, and the next poll reads the comments again.
6. After a save the monitor keeps the merged positions the save returns, not the
   ones it sent. Those include PRs another monitor of the same repository has read,
   so it does not handle that monitor's comments a second time.
7. The `CycleResult` schema check on the cycle's own result is gone. The loop
   builds that map itself, so the check could only fail on a bug in the function
   that ran it.
8. Three log messages move to `system.edn`, and item 4 adds one.

Miniforge wrote this change in a dogfood run. Its version had dropped the handler
in item 3, so an exception in one PR's cycle would have ended the monitor without
its `loop-stopped` event. Review put it back and added the test. Items 4 to 6 fix
errors main has as well, found in review.

Two limits, which main has too:

1. If the process is killed while it handles a PR's comments, the ones it had not
   reached are not read again.
2. Two monitors that read the same PR at the same moment can both handle a comment.

## Testing Plan

1. New tests in `monitor_loop_test.clj` cover:
   1. With `:pr-numbers`, the loop calls `poll-prs` with exactly those numbers and
      never `poll-open-prs`; without it, the reverse.
   2. With `:pr-numbers`, an empty answer stops the loop with `:no-open-prs`, and a
      failed poll is retried.
   3. Given two PRs where the first one's cycle throws an exception or a map, the
      other PR's cycle still runs, the loop polls again, and the error is logged
      with its PR number.
   4. Given two change requests where the first one's handler throws an exception or
      a map, the second is still handled, and the error is logged with its PR and
      comment.
   5. Given a batch that cannot be classified, nothing is saved.
   6. Given a save that fails, no comment is handled and the cycle reports it; when the
      next save lands, the comment is handled once.
   7. Given two monitors of one repository, the one that saved last does not see the
      other's handled comments as new.
   8. Given a handler's exception caused by an interrupt or a JVM error, that cause
      leaves the loop, an interrupt is set on the thread again, and the monitor
      reports that it stopped as `:failed`.
   9. Given a subscriber that throws on the `loop-started` event, the monitor reports
      that it stopped as `:failed`.
2. The tests for the monitor loop, its handlers and the poller pass under Babashka.
   CI runs them on the JVM.
3. Twenty-three deliberate breakages of the loop and the cycle each fail a test.

## Deployment Plan

None. Nothing sets `:pr-numbers` yet, so the loop behaves as it did.

## Related Issues/PRs

1. [#3341](https://github.com/miniforge-ai/miniforge/pull/3341) adds `poll-prs`
   and is merged.
2. The spec is `work/observe-own-prs.spec.edn`. Its last part, the observe phase, is
   not in this PR.

## Checklist

- [x] Tests cover the new behavior
- [x] No behavior change without `:pr-numbers`, other than the error handling in items 3 to 6
- [x] Each source file has at most three layers
