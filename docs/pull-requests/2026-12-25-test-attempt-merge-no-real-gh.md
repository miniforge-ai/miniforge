<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test(pr-lifecycle): stop a merge test from running the real gh

## Overview

`merge_test/attempt-merge-conflicting-with-policy-disabled-falls-through-test`
ran the real `gh pr view 123 --json headRefOid,state,mergeCommit` from
`/tmp`. It now replaces `merge/read-pr-head` the way its sibling tests do,
and `merge_test` makes no `gh` call.

## Motivation

`merge/attempt-merge` reads the PR's head before it checks readiness
(`:read-head read-pr-head`, added in #2258). The other attempt-merge tests
replace `merge/read-pr-head`, or `merge/run-gh-command` under it. This test
replaced neither, so it shelled out to `gh`.

1. Tests must not call GitHub.
2. The test passed only because `gh` failed. Where `gh` could read PR 123
   (for example with `GH_REPO` set), `settled-pr` would act on that PR's
   real state, and a merged or closed PR 123 would change the result the
   test checks.

A per-test count of the `gh` commands each test sends through
`babashka.process` found this test as the only caller in the namespace: one
command per run.

## Changes in Detail

1. In that test's `with-redefs`, `merge/read-pr-head` returns
   `(dag/err :head-unavailable "not read")`, the stub its siblings use. A
   failed head read is what the test got from `gh` before, so it takes the
   same path to `:not-ready`.
2. No source changes.

## Testing Plan

Run through the shared JVM scheduler with a temporary `MINIFORGE_HOME`. A
harness replaced `babashka.process/shell`, `sh` and `process` so that any
`gh` command was recorded and failed, never run:

1. Before, on main: 19 tests, 49 assertions, 0 failures. One `gh` command,
   from this test.
2. After: 19 tests, 49 assertions, 0 failures. Zero `gh` commands.
3. clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files` on the file: no
   findings.

## Deployment Plan

None. Test-only change.

## Related Issues/PRs

1. #2258 added the head read to `attempt-merge` and the first of the
   stubs in the other attempt-merge tests.
2. Found while testing #3345, whose test harness counted the `gh` calls of
   the pr-lifecycle tests.

## Checklist

1. `merge_test` sends no `gh` command.
2. The test's assertions are unchanged and pass.
3. Existing test names are unchanged.
