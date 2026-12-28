<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# chore(pr-lifecycle): remove ci-checks/get-pr-status, which nothing calls

## Overview

`ci-checks/get-pr-status` ran `gh pr view --json
state,mergeable,reviewDecision,statusCheckRollup,headRefOid` and returned
gh's output unparsed as `{:raw output}`. Nothing outside its own two
tests calls it. This PR deletes the function and those tests under
no-dead-code (008).

## Motivation

1. `git grep get-pr-status` on main finds the definition, its two tests
   in `ci_monitor_test.clj`, and a protocol method of the same name in
   `specs/archived/operational-modes.spec`, an archived spec with no code
   behind it. The pr-lifecycle interface does not expose it, and no
   string-built require names it.
2. #3392, which keeps gh output out of error data and logs, found it
   while listing every place gh output is kept whole. Its ok result
   carried gh's output as data, not in an error or a log, so #3392 left
   it alone. It is dead code.

## Changes in Detail

1. `ci_checks.clj`: delete `get-pr-status`. The namespace docstring said
   it runs `gh pr view`; it now names `gh pr checks` and
   `gh run view --log-failed`, the two commands left.
2. `ci_monitor_test.clj`: delete `get-pr-status-success-test`,
   `get-pr-status-failure-test` and their section marker.

## Testing Plan

1. clj-kondo and stratum-lint on both files: 0 errors and 0 warnings.
2. `git grep get-pr-status` after the change, outside
   docs/pull-requests, finds only the archived spec.
3. ci-monitor-test, ci-checks-gh-test, ci-monitor-property-test and
   gh-output-test, through the shared JVM lock with main a20235cca4 merged
   in: 83 tests, 1457 assertions, 0 failures.

## Deployment Plan

No migration. No caller changes.

## Related Issues/PRs

1. #3392 listed this function among the places that keep gh output
   whole.

## Checklist

1. No code references the deleted function.
2. The namespace docstring matches the commands the namespace still runs.
