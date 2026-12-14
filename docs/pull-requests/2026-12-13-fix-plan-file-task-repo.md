<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: Run a plan file's tasks in the repository holding the file

## Overview

`mf run plan.edn` (and `mf run dag.edn`) now runs its tasks in the repository holding the file. Before, it used the
repository of the working directory.

## Motivation

A plan or DAG file skips the spec runner. `plan-executor/execute-plan` builds its own context, and that context did
not name a repository. Each task's worktree and branch, and each merge of a task's several parents, then used the
process's working directory.

## Changes in Detail

1. `bases/cli/.../commands/plan_executor.clj` `execute-plan`: finds the repository holding the file and puts it in
   the context twice. The DAG's parent-branch merges read `:execution/repo-path`. Each task's own run reads
   `[:execution/opts :repo-path]`.
2. `bases/cli/.../commands/plan_format.clj`: the DAG-to-plan normalization, moved unchanged out of
   `plan_executor.clj`. That file had four layers, and the stratum-lint hook refuses a commit that touches it as it
   was. The move is its own commit.
3. `plan_format_test.clj`: renamed from `plan_executor_test.clj`, which tested only the normalization.
4. `plan_executor_pipeline_test.clj`: unit test for a file inside and outside a repository.
5. `plan_file_repo_worktree_integration_test.clj`: a plan of three tasks, where the third depends on the other two, is
   run from another repository.

### Behavior notes

1. A file in no repository (written to a temp directory, for example) still runs in the working directory's.
2. Tasks are still cut from `main`, as before.
3. Governed runs of a plan or DAG file are refused before this code runs, as before.

## Testing Plan

1. `plan-file-repo-worktree-integration-test` runs a plan file through `run-cmd`, the DAG executor and the worktree
   executor, in temp repositories. On main 9 of its 11 assertions fail. With the change, all 15 pass.
   Some assertions run only for a task that started, and on main one task never did.
2. The plan executor, normalization and run exit code unit tests pass: 9 tests, 43 assertions.

Not tested: a real `mf run plan.edn` with an LLM.

## Deployment Plan

Ships with the next CLI build. No config or data migration.

## Related Issues/PRs

1. Depends on the resume fix (`fix/resume-task-repo`), which adds the shared test set-up.
2. PR #2543 fixed the spec's own run, and PR #2959 its plan's tasks. PR #2959 listed this case as not covered.

## Checklist

- [x] Regression test fails on main and passes here
- [x] clj-kondo and stratum-lint clean on changed files
- [x] Base branch: `fix/resume-task-repo`, then `main` once that PR merges
