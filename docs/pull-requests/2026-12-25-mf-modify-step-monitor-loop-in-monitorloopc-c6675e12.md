<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(pr-lifecycle): the PR monitor can watch a given set of PRs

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
4. The `CycleResult` schema check on the cycle's own result is gone. The loop
   builds that map itself, so the check could only fail on a bug in the function
   that ran it.
5. Three log messages move to `system.edn`.

Miniforge wrote this change in a dogfood run. Its version had dropped the handler
in item 3, so an exception in one PR's cycle would have ended the monitor without
its `loop-stopped` event. Review put it back and added the test.

## Testing Plan

1. New tests in `monitor_loop_test.clj` cover:
   1. With `:pr-numbers`, the loop calls `poll-prs` and never `poll-open-prs`;
      without it, the reverse.
   2. With `:pr-numbers`, an empty answer stops the loop with `:no-open-prs`, and a
      failed poll is retried.
   3. Given two PRs where the first one's cycle throws an exception or a map, the
      other PR's cycle still runs, the loop polls again, and the error is logged
      with its PR number.
2. `monitor-loop-test` and `monitor-state-persistence-test` pass under Babashka: 26
   tests, 77 assertions.
3. Five deliberate breakages of the loop each fail a test: no handler, a handler
   for exceptions only, no PR number in the log, ignoring `:pr-numbers`, and
   stopping after the first PR.

## Deployment Plan

None. Nothing sets `:pr-numbers` yet, so the loop behaves as it did.

## Related Issues/PRs

1. [#3341](https://github.com/miniforge-ai/miniforge/pull/3341) adds `poll-prs`.
   This PR is based on its branch and merges after it.
2. The spec is `work/observe-own-prs.spec.edn`. Its last part, the observe phase, is
   not in this PR.

## Checklist

- [x] Tests cover the new behavior
- [x] No behavior change without `:pr-numbers`, other than the error handling in item 3
- [x] Each source file has at most three layers
