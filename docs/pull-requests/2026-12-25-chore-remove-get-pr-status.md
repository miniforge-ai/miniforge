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
2. The gh-output PR (fix/gh-output-out-of-errors) found it while listing
   every place gh output is kept whole. Its ok result carried the output
   as data, so it was not part of that leak, but it is dead code.

## Changes in Detail

1. `ci_checks.clj`: delete `get-pr-status`. The namespace docstring said
   it runs `gh pr view`; it now names `gh pr checks` and
   `gh run view --log-failed`, the two commands left.
2. `ci_monitor_test.clj`: delete `get-pr-status-success-test`,
   `get-pr-status-failure-test` and their section marker.

## Testing Plan

1. clj-kondo and stratum-lint on both files: 0 errors and 0 warnings.
2. `git grep get-pr-status` after the change finds only the archived spec.
3. ci-monitor-test, through the shared JVM lock on the base 6699b5b5a: 56
   tests, 137 assertions, 0 failures.

## Deployment Plan

No migration. No caller changes.

## Related Issues/PRs

1. The gh-output PR (fix/gh-output-out-of-errors) listed this function
   among the places that keep gh output whole.

## Checklist

1. No code references the deleted function.
2. The namespace docstring matches the commands the namespace still runs.
