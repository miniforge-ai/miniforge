<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): a run completed with warnings ends the pipeline loop

## Overview

`runner-outcome/terminal-state?` counted a run as ended when it was
completed, failed or cancelled. It read completed through
`phase/succeeded?`, which is `(= :completed ...)`, so a run completed
with warnings was not terminal. The pipeline loop then ran another
iteration with no current phase, and that iteration failed the run.

`terminal-state?` now also accepts `:completed-with-warnings`.
`registry/succeeded?` is unchanged: it judges a result map, and other
callers rely on it meaning a clean completion.

## Motivation

A run completes with warnings when a DAG phase records that the
checkout lacks the work of tasks an earlier attempt finished
(`execution-dag/record-combined-unavailable` sets
`:execution/completed-with-warnings?`). When the machine reaches
`:completed`, `ctx/sync-machine-projections` reports the status as
`:completed-with-warnings`.

On main 48ff3ee95, the new full-loop test, whose only phase records
that and completes the run, ends with:

1. `:execution/status` `:failed`, not `:completed-with-warnings`.
2. `:execution/errors` `[:dag-combined-output-unavailable
   :missing-current-phase]`: the warning, then the failure of the
   iteration the loop ran after the run had completed.

So every run that completed with warnings was reported as failed.
Copilot found this on PR #3328 (thread 5055775647), where a deadline
makes the extra iteration more likely; the defect is on main without
one.

## Changes in Detail

| File | Change |
|------|--------|
| `runner_outcome.clj` | `terminal-state?` also accepts `:completed-with-warnings`, with a docstring saying why. |
| `runner_extended_test.clj` | `terminal-state-test`, renamed `test-a-run-that-has-ended-is-terminal`, checks that a run completed with warnings is terminal. |
| `runner_phase_step_test.clj` (new) | `ran-phase-rate-limit-message` reads the phase's text only while the run goes on. |
| `projects/miniforge/test/.../runner_completed_with_warnings_test.clj` (new) | The whole pipeline loop, through `execute-pipeline-loop`, for a run whose phase completes it with warnings. |

`terminal-state?` has two other callers:

1. `execute-pipeline-loop` checks it before the first iteration and
   before each next one. This is the fix.
2. `runner-phase-step/ran-phase-rate-limit-message` skips its check
   when the step ended the run. It now also skips a run completed with
   warnings, so a rate-limit text in the phase that ran no longer turns
   that run into a `:rate-limited` failure. It keeps its outcome, as a
   completed run's does.

`runner/terminal-state?` is the same function, and its only callers are
tests.

`runner-iteration/execute-single-iteration` has its own check of the
same kind: a stop during a phase is not recorded when the phase
completed the run, read as `(= :completed ...)`. PR #3328 fixes that
check (94c758490), so this PR leaves it alone to avoid a conflict.

## Testing Plan

Run with a temporary `MINIFORGE_HOME` and CI's git config:

1. `runner-completed-with-warnings-test` (new, project),
   `test-a-run-completed-with-warnings-ends-the-loop`: a one-phase
   pipeline whose phase records combined-unavailable and completes the
   run, through `execute-pipeline-loop` with `max-phases` 50. The run
   is `:completed-with-warnings`, the phase ran once, and the only error
   is the warning. On main it fails two of these three.
2. `runner-extended-test`, `test-a-run-that-has-ended-is-terminal`:
   `terminal-state?` of a `:completed-with-warnings` run is true.
3. `runner-phase-step-test` (new),
   `test-the-phases-rate-limit-text-is-read-only-while-the-run-goes-on`: with a rate-limit text as the
   error of the phase that ran, a running run reads it, and a run
   completed, completed with warnings or failed reads none.
4. `runner-pipeline-test`, `runner-test`, `runner-iteration-test` and
   `runner-iteration-control-test`.
5. Mutant: `terminal-state?` without the new clause, as on main. It
   must fail a test above.
6. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.

Results:

1. On main 48ff3ee95, the loop test fails two of its three assertions:
   the run ends `:failed`, with errors
   `[:dag-combined-output-unavailable :missing-current-phase]`.
2. With the fix, the namespaces of items 1, 2 and 4 ran 101 tests with
   228 assertions, 0 failures and 0 errors. `runner-phase-step-test`
   ran 1 test with 4 assertions, 0 failures.
3. The mutant, over the namespaces of items 1, 2 and 3, failed 3
   assertions: one in each.
4. The loop test takes 208 ms, so it is a project test.
   `runner-phase-step-test` takes under 1 ms. `terminal-state-test`
   (now `test-a-run-that-has-ended-is-terminal`) took 162 ms in one run and under 100 ms in another; its body is
   four map checks, and its namespace's `:each` fixtures make a
   checkpoint root for every test.
5. clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files`: clean.

A rename commit gives the three tests this PR adds or changes
`test-<behavior>` names and `given … → …` strings, as the testing
standard asks. `terminal-state-test`'s earlier cases are reworded to the
same form. The loop test's numbers are named: `max-phases`, the phase's
budget and its empty metrics. No assertion changes what it checks. The
branch also merges main.
After it: the three namespaces ran 39 tests and 78 assertions, 0
failures and 0 errors; the loop test took 695 ms. With `terminal-state?`
as on main, they fail 4 assertions. clj-kondo reports nothing, and `bb
lint:stratum-files` passes on the three test files.

## Deployment Plan

None. A run that completes with warnings now reports that, and ends,
where it used to report a failure.

## Related Issues/PRs

1. PR #3328 (`fix/governed-pipeline-timeout`): Copilot's thread
   5055775647 found this; #3328 merges main after this PR and adds a
   test of a run completed with warnings at its deadline.
2. `execution-dag/record-combined-unavailable`: the producer of the
   status.

## Checklist

1. [x] Apache header on the new files.
2. [x] No user-facing text added.
3. [x] The new test of 100 ms or more is a project test.
4. [x] Results recorded above.
