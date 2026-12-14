<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: Cut a plan task's worktree from the spec's repository

## Overview

Each task of a plan runs as its own sub-workflow, in its own worktree. That worktree, and its task branch, now
come from the repository the spec run works on. Before, they came from the repository of the process's working
directory.

## Motivation

PR #2543 gave the spec's own run the right repository and listed this case as a follow-up. `try-dag-execution`
sends every plan with at least one task to the DAG executor, not only plans with several. So a spec with a plan
phase still did its implementation work in the wrong repository.

Cause:

1. The CLI passes the spec's repository to the runner as the `:repo-path` option.
2. `dag-sub-workflow/task-sub-opts` builds each task's options from the parent run's context. It carried the
   branch, event stream and other settings, but not `:repo-path`.
3. The task's own run then used the runner's default, `"."`.

Merges of a task's several parents already ran in the spec's repository (`dag-merge-git/host-repo-path`). The
parents' branches were in the other repository, so such a merge could not find them.

## Changes in Detail

1. `components/workflow/.../dag_sub_workflow.clj` `task-sub-opts`: passes on the parent run's `:repo-path` when
   it has one.
2. `components/workflow/test/.../dag_resilience_execution_test.clj`: unit test for the option, present and absent.
3. `projects/miniforge/test/.../spec_repo_worktree_integration_test.clj`: the run now has a plan of one task. The
   test checks the worktree of that task as well as the worktree of the spec's own run.

### Why the run's options are the source

1. `default-spec-branch` already reads the tasks' base branch from the same options. The repository and the
   branch to cut from stay together.
2. `host-repo-path` falls back to the parent's worktree path. In a governed run that path is inside the capsule
   and does not exist on the host.

### Behavior change for same-repository runs

A run with no `:repo-path` option keeps the old default. A spec in the working directory's own checkout resolves
to the same repository as before. A spec in a linked worktree on a detached HEAD now has its tasks cut from that
worktree's commit, as its own run already was.

## Testing Plan

1. `ai.miniforge.cli.workflow-runner.spec-repo-worktree-integration-test` runs a spec through the real CLI context,
   runner, plan phase, DAG executor and worktree executor. The spec supplies its plan of one task, so no LLM is called.
   A second temp repository stands in for the working directory's. Without the source change,
   4 of 10 assertions fail. With it, all pass.
2. `dag-resilience-execution-test` checks that `task-sub-opts` passes the option on, and leaves the key out when
   the parent has none. Without the source change, one assertion fails.
3. With the change, the 13 workflow test namespaces that use the DAG orchestrator pass:
   118 tests, 439 assertions.

Not tested: a real `mf run` with an LLM.

## Deployment Plan

Ships with the next CLI build. No config or data migration.

## Related Issues/PRs

1. PR #2543 fixed the spec's own run.
2. Issue #2377 (gap 4 in its comment) is where the bug was first seen.

Not in this PR:

1. Plan and DAG files run directly (`plan-executor/execute-plan`). That command builds its own context without
   the file's repository, so its tasks still use the working directory's.
2. `mf resume <id>`: `resume.clj` passes no `:repo-path`, so neither the resumed run nor its tasks have one.
3. Governed runs: `sandbox-clone-target/infer-repo-url` falls back to the working directory's `origin` when the
   spec's repository has none.

## Checklist

- [x] Regression test fails on main and passes here
- [x] clj-kondo and stratum-lint clean on changed files
- [x] Base branch: `main`; depends on nothing
