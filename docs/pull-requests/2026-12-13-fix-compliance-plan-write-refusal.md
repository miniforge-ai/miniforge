<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow-compliance-scanner): the plan phase fails when its report is not written

## Overview

The compliance workflow's `:compliance-plan` phase writes the work spec
(`docs/compliance/<date>-compliance-delta.md`) and the delta report (`.miniforge/compliance-report.edn`)
into the scanned repo. `enter-compliance-plan` ignored what both writers returned. With #2943 a writer
returns an anomaly, and writes nothing, when the path goes through a symbolic link in the scanned repo.
The phase still reported success and passed its plan to `:compliance-execute`.

This PR checks both results. A refusal makes the phase result an error with no plan, and
`leave-compliance-plan` fails the phase, as `enter-compliance-scan` and `leave-compliance-scan` already
do for a refused rule.

## Motivation

A push security review on #2943 found the gap: the writers refuse, but the workflow did not act on it.
It is split from #2943 to keep that PR under the 600-line budget, and because it changes a different
component.

## Layer

Application: `workflow-compliance-scanner` only. Base branch: `main`. It does not depend on #2943 to
build or pass its tests, which stub the writers; on `main` the writers never return an anomaly, so the
change has no effect until #2943 merges.

## Changes in Detail

1. `enter-compliance-plan` keeps both writers' results. When either is an anomaly, the result is
   `{:status :error :error {:message :data}}` from the first one, with no `:output`, so no plan reaches
   `:compliance-execute`.
2. `leave-compliance-plan` fails the phase on a result that did not succeed (`phase/fail-phase`) and
   does not count it as completed. A successful result is handled as before.
3. `deps.edn` lists `anomaly`, which `phases.clj` now requires.

## Behavior Changes

A compliance workflow whose work spec or delta report path goes through a link now fails at
`:compliance-plan` instead of reporting success.

## Known Limits

1. Both writers run before the check, so a refused work spec does not stop the delta report from being
   written; each write is guarded on its own.
2. The error carries the first refusal only. The second, if any, is not reported.

## Testing Plan

`plan_write_refusal_test.clj` runs the phase's enter and leave with the plan and both writers stubbed:

1. The work spec refused: the phase is `:failed`, its error data is the refusal's, no plan is stored, and
   the phase is not counted as completed.
2. The delta report refused: the same.
3. Both written: the phase completes and is counted.

### Results

`plan-write-refusal-test`, `scan-refusal-test` and `phases-test`: 22 tests, 79 assertions, 0 failures,
0 errors.

### Mutants

Each mutant was applied in memory and the three test namespaces were run (baseline: 22 tests, 79
assertions, all passing). Each was killed:

1. W1, both writers' refusals ignored: 8 failures.
2. W2, only the work spec checked: 4 failures.
3. W3, only the delta report checked: 4 failures.
4. W4, `leave-compliance-plan` not failing a refused plan: 4 failures.
5. W5, `leave-compliance-plan` counting a refused plan as completed: 2 failures.

## Deployment Plan

None.

## Related Issues/PRs

1. #2943: the writers' link refusals this phase now acts on.

## Checklist

- [x] Both writer results are checked with `anomaly/anomaly?`
- [x] A refused write gives an error result with no plan, and the phase fails
- [x] A test and a mutant for each check
