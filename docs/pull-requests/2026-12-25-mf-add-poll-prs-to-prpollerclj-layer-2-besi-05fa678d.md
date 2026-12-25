<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(pr-lifecycle): poll GitHub for a given set of PRs

## Overview

`pr-poller` gains `poll-prs`, which takes a set of PR numbers and returns the ones
that are still open, in the shape `poll-open-prs` returns.

This is the first of three changes. The second
([#3355](https://github.com/miniforge-ai/miniforge/pull/3355)) makes the monitor
loop use it; the third will make the observe phase name its run's PRs.

## Motivation

The observe phase starts the PR monitor with the author it runs as, which is the
operator's own GitHub login. The monitor then acts on every open PR of that
account, including ones other runs, other sessions or the operator opened. It needs
a poll that covers only the PRs it is given.

Filtering `poll-open-prs` would not do. That list stops at 50 PRs, so a PR missing
from it may still be open.

## Changes in Detail

1. `poll-prs` looks up each number with `gh pr view` and keeps the PRs whose state
   is `OPEN`.
2. The first lookup that fails is the result of the whole poll. So is a reply that
   is blank, not JSON, missing a field, or gives a state other than `OPEN`, `CLOSED`
   or `MERGED`, as an error that names the PR. A PR nobody could look up is never
   taken for a closed one.
3. The fields asked for are one constant, shared with `poll-open-prs`.
4. The log message for new comments moves to `system.edn`.
5. The PR also adds the spec it was built from, `work/observe-own-prs.spec.edn`.

Miniforge wrote this change in a dogfood run. Review replaced its nested loop with a
single reduce, and made an incomplete reply return an error; it used to throw.

## Testing Plan

1. The new test in `pr_poller_test.clj` answers from a stand-in for `gh pr view`
   that returns only the fields it is asked for. It covers:
   1. An open, a closed and a merged PR give the open one, equal to what
      `poll-open-prs` returns for it.
   2. No numbers give no PRs.
   3. A failed lookup gives gh's error, even when another PR was found.
   4. A reply that is not JSON, is blank, lacks a field or has no known state gives
      an error with the PR's number.
2. `pr-poller-test` passes under Babashka: 4 tests, 24 assertions.
3. Eight deliberate breakages of `poll-prs` each fail a test.

## Deployment Plan

None. Nothing calls `poll-prs` until the next change.

## Related Issues/PRs

1. [#3355](https://github.com/miniforge-ai/miniforge/pull/3355) is based on this
   branch and merges after it.
2. [#3345](https://github.com/miniforge-ai/miniforge/pull/3345) changed the same
   file; this PR is built on it.

## Checklist

- [x] Tests cover the new behavior
- [x] `poll-open-prs` behaves as before
- [x] `pr_poller.clj` has three layers
