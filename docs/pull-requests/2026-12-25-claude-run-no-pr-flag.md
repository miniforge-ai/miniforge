<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(cli): miniforge run --no-pr

## Overview

`miniforge run --no-pr <file>` runs a spec, DAG, or plan file without
pushing a branch or opening a PR. Each task's release commits its work
locally, and a DAG's dependent tasks fork from their parents' local
branches as before.

## Motivation

A run's release pushes its branch and opens a PR unless the run's
`:execution/opts` has `:create-pr? false`, and `miniforge run` had no
way to set it. Where `gh` cannot authenticate, or the remote refuses
the push, every task's release fails. A failed task fails its
dependents, so such a run never gets past its first layer of tasks,
even when each task's work passes every gate.

## Changes in Detail

| File | Change |
|------|--------|
| `cli/main.clj` | `run` accepts `--no-pr` as a boolean option. |
| `cli/main/commands/run.clj` | `run-spec-workflow` adds `:create-pr? false` to the run's execution options when `--no-pr` is given. |
| `cli/main/commands/plan_executor.clj` | `execute-plan` sets `[:execution/opts :create-pr?]` to false on the context the DAG reads each task's options from. |
| `cli/messages/en-US.edn` | The `run` help lists `--no-pr`. |
| `cli/main/commands/run_test.clj` | A `run-spec-captured` helper returns what `run-spec-workflow` hands the workflow runner; the worktree test uses it. New test: `--no-pr` gives `{:create-pr? false}` execution options, and without it no execution options are passed. |
| `cli/main/commands/plan_executor_pipeline_test.clj` | The stub pipeline records each sub-workflow's options; an `execute-stubbed-plan` helper runs a stubbed plan; the existing test uses it. New test: with `--no-pr` every task's sub-workflow gets `:create-pr? false`, and without it `true`. |

## Testing Plan

- `run-spec-workflow-no-pr-opens-no-pr-test` and
  `plan-run-no-pr-opens-no-pr-for-any-task-test` fail with `run.clj` and
  `plan_executor.clj` as they are on main, and pass with this change.
- `run-test`, `plan-executor-pipeline-test`, `plan-format-test`,
  `main-parse-errors-test`, `run-exit-code-test`, `host-only-paths-test`,
  `runner-control-wiring-test` and `dag-orchestrator-test` ran 65 tests, 236 assertions, 0 failures.
- End to end: `miniforge run --no-pr` on a three-task DAG spec, in a
  host checkout where `gh auth status` fails. The root task's release ran
  with `:create-pr? false`, committed locally, pushed nothing and
  returned `:pr-url nil`. The first dependent task's worktree started
  from that commit. On main, the same spec's root task passed every gate
  and then failed at release with `:gh-auth-failed`, and both dependents
  failed without running.
- clj-kondo reports nothing on the changed files, and
  `bb lint:stratum-files` leaves them unchanged.

## Deployment Plan

None. Runs started without `--no-pr` behave as before.

## Related Issues/PRs

- Builds on #3306, which makes each DAG task take `:create-pr?` from
  its run, and #3307, which moves the plan file formats out of
  `plan_executor.clj` so it can be changed. Both are merged.

## Checklist

- [x] Apache 2.0 headers unchanged on edited sources
- [x] New tests fail without the source change
- [x] `bb lint:stratum-files` leaves the changed files unchanged
- [x] clj-kondo clean on changed files
- [x] User-facing help text in the message catalog
