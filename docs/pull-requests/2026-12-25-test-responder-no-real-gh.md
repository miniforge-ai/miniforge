<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test(pr-lifecycle): stop the responder tests from running the real gh

## Overview

Six `respond-to-comments!` tests in `responder_test` ran the real `gh` for
the PR diff. They now replace `process/sh`, and `responder_test` starts no
process.

## Motivation

`respond-to-comments!` gathers the PR diff before it runs the fixes:
`responder-fix/gather-context` calls `fetch-pr-diff`, which runs
`gh pr diff` through `babashka.process/sh`. The tests replaced the comment
fetch and the GitHub replies, but not this call. Six tests reached it:
`respond-to-comments-with-comments-test`, `-fix-failure-test`,
`-cancelled-fix-test`, `-partial-success-test`,
`-cancelled-dag-with-prs-test` and `-total-failure-test`.

1. Tests must not call GitHub.
2. Whether the real call reached GitHub depended on a second fault.
   `babashka.process` 0.5.22 reads options only from a leading map, so the
   trailing `:dir worktree-path` became two more arguments:
   `gh pr diff 1 :dir /tmp/worktree`, run from the JVM's working directory.
   `gh` refuses that ("accepts at most 1 arg(s), received 3") before any
   request. This PR does not change that call; see Related Issues/PRs.

A count of the `gh` commands each test sends through `babashka.process`
found these six as the only callers in the namespace, one command each.

## Changes in Detail

1. New layer-0 helper `gh-pr-diff-fails`: a stand-in for `process/sh` that
   returns exit 1 with no output, as the real call did. `fetch-pr-diff`
   therefore returns nil, as before, and the tests take the same path.
2. Each of the six tests adds `process/sh gh-pr-diff-fails` to its
   `with-redefs`, next to the stubs it already had.
3. The test namespace requires `babashka.process`.
4. No source changes.

## Testing Plan

Run through the shared JVM scheduler with a temporary `MINIFORGE_HOME`. A
harness replaced `babashka.process/shell`, `sh` and `process` so that any
`gh` command was recorded and failed, never run. It ran all 53
pr-lifecycle test namespaces:

1. Before, on main at a0b0847f6: 581 tests, 3107 assertions, 0 failures.
   Six `gh` commands, all `gh pr diff` from the six tests above.
2. After: 581 tests, 3107 assertions, 0 failures. Zero `gh` commands.
3. clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files` on the file: no
   findings.

## Deployment Plan

None. Test-only change.

## Related Issues/PRs

1. #495 added the PR diff fetch to `respond-to-comments!`.
2. #3347 stopped the last other pr-lifecycle test that ran `gh`.
3. Found while testing #3345, whose harness counted the `gh` calls of the
   pr-lifecycle tests.
4. The call shape above also means `mf pr respond` never gets the PR
   diff: `fetch-pr-diff` always returns nil, so fix specs never carry the
   "PR Diff" section. That fix is a separate PR.

## Checklist

1. `responder_test` starts no process.
2. The tests' assertions are unchanged and pass.
3. Existing test names are unchanged.
