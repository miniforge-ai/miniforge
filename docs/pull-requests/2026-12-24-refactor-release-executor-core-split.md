<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(release-executor): move the release pipelines out of core.clj

## Overview

`release-executor/core.clj` uses six stratum layers on main, over the
three-layer budget (SL003). The pre-commit stratum check refuses any
commit that stages it, so no change to core.clj can land. This PR moves
code only: core's layers 3 to 5 (`with-provenance`, `step-create-pr`,
`step-update-pr-body`, `execute-release-phase` and `publish-release`)
move to a new namespace, `release-executor.pipeline`. core keeps
layers 0 to 2. Each file uses three layers.

`pr_body_test.clj` uses four layers on main, and its calls to
`step-update-pr-body` must name the new namespace. Its
`step-update-pr-body` tests move unchanged to
`step_update_pr_body_test.clj`, so both test files are within the
budget.

## Size

```text
MINIFORGE_PR_BUDGET_OVERRIDE: 690/600 lines; a behaviour-neutral move, counted once deleted and once added.
```

The move is behaviour-neutral and counts each line twice. It was 647
lines until main added a step-update-pr-body test to pr_body_test.clj,
which this PR moves with the others. Any smaller
move leaves core.clj, or pr_body_test.clj, SL003, over three layers,
and the staged stratum check refuses that commit.

### Commit-budget override

The test move is its own commit, within the 200-line budget. The source
move commit is 487 reportable lines and was committed with
`MINIFORGE_COMMIT_BUDGET_OVERRIDE`: the move is behaviour-neutral, and
any smaller move leaves core.clj SL003.

## Motivation

PR #3368's review fixes change core's `step-check-gh-auth` and the
three release pipelines. The stratum gate refuses those edits while
core.clj is SL003.

## Changes in Detail

| File | Change |
|------|--------|
| `release_executor/core.clj` | Layers 3 to 5 removed. The five private helpers the moved code calls, `gh-exec-opts`, `effect-key`, `effect-report`, `pr-body-needs-update?` and `render-pr-body-fallback`, are now public (`defn-` to `defn`); only their visibility changed. They stay out of the interface. |
| `release_executor/pipeline.clj` | New. The five moved defs, each the same form as on main except that core's defs are named through the `core` alias. Their stratum labels are 0 to 2. |
| `release_executor/interface.clj` | `execute-release-phase` and `publish-release` name `pipeline`'s vars. Every public name is kept. |
| `release_executor/publication.clj` | `step-create-pr` and `step-update-pr-body` come from `pipeline`. |
| `core_pipeline_test.clj`, `core_sandbox_test.clj`, `crash_matrix_test.clj`, `release_retry_test.clj` | Require `pipeline` and name the moved vars through it. |
| `pr_body_test.clj` | `make-state`, `degraded-body-state` and the seven `step-update-pr-body` tests move out. The ns docstring names the new file. |
| `step_update_pr_body_test.clj` | New. The moved tests and helpers. It uses `core-sandbox-test`'s `create-mock-executor`, whose body is the same as `pr-body-test`'s. |

The moved tests keep their names, since they move unchanged.

## Testing Plan

Run with a temporary `MINIFORGE_HOME`:

1. Form comparison of every def. Each def of main's core.clj was parsed
   with edamame and compared as data with the def of the same name in
   the new core.clj or pipeline.clj. Metadata, which holds the stratum
   labels, is not part of the comparison. A regex literal compares by
   its text, because edamame reads one as a `java.util.regex.Pattern`
   and two Patterns never compare equal: without this, four untouched
   defs with regex literals report as changed. In pipeline.clj, `core/x`
   reads as `x`. Output:

   ```text
   SAME-but-public core effect-key
   SAME-but-public core effect-report
   SAME-after-unqualify pipeline execute-release-phase
   SAME-but-public core gh-exec-opts
   SAME-but-public core pr-body-needs-update?
   SAME-after-unqualify pipeline publish-release
   SAME-but-public core render-pr-body-fallback
   SAME-after-unqualify pipeline step-create-pr
   SAME-after-unqualify pipeline step-update-pr-body
   SAME-after-unqualify pipeline with-provenance
   COUNT core SAME 36
   COUNT core SAME-but-public 5
   COUNT pipeline SAME-after-unqualify 5
   ```

   `SAME-but-public` means the form is the same apart from `defn-`
   becoming `defn`: the five helpers' visibility is all that changed.
   `SAME-after-unqualify` means it is the same once `core/x` reads as
   `x`. No def was added, removed or otherwise changed. As a check of the comparer, a copy of pipeline.clj whose
   `publish-release` has `core/step-verify-prepared` replaced by
   `core/step-validate-diff` gives `CHANGED pipeline publish-release`.
2. The same comparison for each changed caller and test, reading
   `core/x`, `sut/x` and `pipeline/x` as `x`, with pr_body_test.clj
   compared against the two new test files together:

   ```text
   FILE core_pipeline_test.clj defs 73 differing 0
   FILE core_sandbox_test.clj defs 30 differing 0
   FILE crash_matrix_test.clj defs 16 differing 0
   FILE release_retry_test.clj defs 11 differing 0
   FILE pr_body_test.clj defs 16 differing 0
   FILE interface.clj defs 19 differing 0
   FILE publication.clj defs 1 differing 0
   ```

3. The release-executor test namespaces, `step-update-pr-body-test`
   included, the four release-executor project tests, and the callers
   through the interface: `release-test`, `release-publish-test`,
   `pr-lifecycle.integration-test`, `phase.handoff-test`,
   `workflow.artifact-persistence-test` and
   `cli.main.commands.artifact-cmds-test`.
4. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them without warn mode.

Results: the 28 namespaces of item 3 ran 414 tests and 1333 assertions,
with 0 failures and 0 errors. The moved `step-update-pr-body` tests take
under 1 ms each. clj-kondo: 0 errors, 0 warnings. `bb
lint:stratum-files` passes on the 10 changed files; its autofix changed
only the moved tests' stratum labels.

### Main merge

Merging main a8306f365c conflicted in `pr_body_test.clj`: main added
`step-update-pr-body-records-out-of-scope-findings-test` there (#3410).
It moves to `step-update-pr-body-test` with the other step tests,
calling `pipeline/step-update-pr-body`, with the `review-fixtures`
require. `pr_body_test.clj` keeps this PR's version. Main's only change
to core.clj since this PR's base is `format-review-decision`, which
stays in core.clj, so the moved defs still match main's.

`step-update-pr-body-test`, `pr-body-test`, `metadata-test`,
`sandbox-test`, `core-pipeline-test` and `core-sandbox-test` ran 172
tests with 471 assertions, 0 failures and 0 errors. A mutant that drops
the review findings from the fallback body was caught with 3 failures,
all in the moved test.

## Deployment Plan

None.

## Related Issues/PRs

1. PR #3368 (`fix/release-gh-token-bound`) stacks on this PR and merges
   after it.

## Checklist

- [x] Apache 2.0 header on the new files and the PR doc
- [x] Every moved def is the same form as on main
- [x] The release-executor interface keeps every public name
- [x] `bb lint:stratum-files` passes without warn mode
- [x] clj-kondo clean on changed files
- [x] PR-budget override and its reason recorded here
