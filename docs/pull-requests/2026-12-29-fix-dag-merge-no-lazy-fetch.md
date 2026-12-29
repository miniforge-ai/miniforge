<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): DAG merge and landing steps fetch no missing object

## Overview

Every git step of a multi-parent merge, of the combined output's landing and of the plan's brick probe now runs with
`GIT_NO_LAZY_FETCH=1`, and so do the one-task probes. In a partial clone, a step that needs an object the clone lacks
fails instead of fetching it.

## Motivation

1. In a partial clone git fetches an object it lacks from the promisor remote when a step needs it. The merge and
   landing steps run in the run's own repository, so they now read only what it holds.

## Changes in Detail

1. `dag-merge-git/no-lazy-fetch-env` holds `GIT_NO_LAZY_FETCH=1`. `run-git`, which runs every merge, landing and
   brick-probe step, starts git with it over `release/local-git-env`.
2. `dag-one-task/git-output` adds it to the probes' `:extra-env`, beside `GIT_OPTIONAL_LOCKS=0`.

## What a partial clone's run reports

1. A merge whose worktree needs a missing file: the merge fails with `:dag.merge/merge-failed-worktree`, git's
   message under `:git/stderr`.
2. A merge that needs a missing file of a later parent: `:dag.merge/merge-failed-fatal`, exit 128.
3. A landing whose combined work holds a missing file: `:dag/combined-landing-failed`, with git's message, and the
   checkout is unchanged.
4. The plan's brick probe in a clone without trees (`--filter=tree:0`) reads every brick as absent, as it reads one
   whose config is refused. The only effect is an extra ordering edge in the plan, on the task that creates the brick.
   In a clone without blobs (`--filter=blob:none`) a brick directory is a tree the clone holds, and the probe answers as
   in a full clone.

## Testing

1. Project rows in `dag-merge-partial-clone-integration-test`, with real git: a partial clone of a local repository.
   Each row first shows the object is missing, then runs the step, then shows it is still missing, so nothing was
   fetched through any transport. A merge worktree whose files are missing (758 ms), a merge that needs the second
   parent's file (1112 ms), a landing that needs a new file (759 ms), and the brick probe in a clone without trees
   (534 ms). They start git processes, so they are under `projects/miniforge/test`.
2. `dag-merge-git-test` and `dag-one-task-test`: the merge step's git and each probe start with the variable.
3. Those namespaces with `dag-combined-output-integration-test`, `merge-parent-branches-integration-test`, the config
   programs and hooks integration tests and `dag-plan-bricks-test`: 85 tests, 362 assertions, 0 failures.
4. Two mutants, each killed: `run-git` without the variable (by the four project rows and the env row), and the probes
   without it (by the probe env row).

## Size

132 reportable lines in two commits, under the 600-line budget.

## Checklist

- [x] No merge, landing or probe step fetches a missing object
- [x] Each failure a partial clone gives is stated
- [x] Each behaviour change has a test, and a mutant each test kills
