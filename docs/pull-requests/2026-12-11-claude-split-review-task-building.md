<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(review): move reviewer-task building and verdict handling out of review.clj

## Overview

`phase_software_factory/review.clj` has five layers on main, and rule 210
allows three. The pre-commit stratum lint (SL003) rejects any commit that
touches the file, so no change to `review.clj` can land. This PR moves two
groups of functions, unchanged, into their own namespaces:

1. `review-task`: building the reviewer's task from the execution context.
   `rehydrate-from-paths`, `changed-file-paths`, `build-verify-review-input`,
   `resolve-implement-artifact` and `build-review-task`.
2. `review-verdict`: what a review verdict does to the context. The three
   terminal-anomaly attachers, `attach-repair-handoff`, `record-fingerprint`,
   `record-blocking-count`, `mark-completed`, `apply-verdict` and
   `record-review-cycle`.

`review.clj` keeps the interceptor: `enter-review`, `leave-review`,
`error-review`, the defaults registration and the `:review` defmethod. It
now has three layers.

There is no behavior change.

## Motivation

The next PR in this stack sends the warnings of implement's gates to the
reviewer. That needs a four-line change to `build-review-task`, and the
lint blocks any commit to `review.clj`. Clearing the layer debt also
unblocks later fixes to the review phase.

## Commit budget override

The commit that removes the moved code from `review.clj` is over the
200-line commit budget, and carries `MINIFORGE_COMMIT_BUDGET_OVERRIDE`
with the reason. It cannot be split. Removing only the task group leaves
`review.clj` at four layers, and removing only the verdict group leaves it
at five, so the lint rejects either half on its own. The operator approved
this one override. The PR is under the 600-line PR budget.

## How this PR was made

1. Listed the top-level forms in `review.clj` and the forms each one calls.
2. Copied each group into its new file line for line. The three functions
   `review.clj` still calls (`build-review-task`, `apply-verdict`,
   `record-review-cycle`) are public; the rest stay private.
3. Removed the groups from `review.clj`, called the three functions through
   the new aliases, renumbered the layers and dropped the four requires
   `review.clj` no longer uses.
4. Compared each of the 23 forms with its text on main using a script. They
   are identical apart from `^{:stratum N}` metadata, `defn-` becoming
   `defn` for the three public functions, the three namespace-qualified
   call sites and one docstring's layer number.

## Changes in Detail

1. `review_task.clj` (new): the task-building group, in layers 0 to 2.
2. `review_verdict.clj` (new): the verdict group, in layers 0 and 1.
3. `review.clj`: the two groups removed. `enter-review` calls
   `review-task/build-review-task`; `leave-review` calls
   `review-verdict/apply-verdict` and `review-verdict/record-review-cycle`.
   The docstring of `validated-and-registered-review-defaults?` names the
   defmethod's new layer.
4. `release_state.clj`: two docstrings that point at
   `review.clj/rehydrate-from-paths` now point at `review_task.clj`.
5. `review_artifact_resolution_test.clj` and
   `review_behavior_addendum_test.clj`: the private vars they test are read
   from `review-task`. No assertion changed.

## What this does not change

No function body, test assertion or prompt changes. The review phase runs
the same code in the same order.

## Testing Plan

1. `clojure -M:dev:test` on
   `ai.miniforge.phase-software-factory.review-artifact-resolution-test`,
   `review-behavior-addendum-test`, `review-cause-event-test`,
   `review-convergence-config-test`, `review-repair-loop-test`,
   `review-reviewer-failure-test`,
   `ai.miniforge.workflow.phase-metrics-single-count-test`,
   `phase-transitions-test` and `gate-decision-acknowledgment-test`:
   116 tests, 393 assertions, 0 failures, 0 errors.
2. stratum-lint: `review.clj` on main reports SL003 (5 distinct layers);
   `review.clj`, `review_task.clj` and `review_verdict.clj` after this PR
   report nothing. clj-kondo on the changed files: 0 errors, 0 warnings.

## Deployment Plan

Merges to main. No configuration change.

## Related Issues/PRs

1. Next in the stack: the reviewer and implementer see implement's gate
   warnings (branch `claude/review-sees-implement-gate-warnings`).
2. Then: the stale-references gate denies a removed def'd name and warns on
   a removed keyword (branch `claude/stale-refs-keywords-warn`).

## Checklist

1. [x] No behavior change; tests pass unchanged apart from var lookups.
2. [x] Each moved form checked against main.
3. [x] PR doc added.
