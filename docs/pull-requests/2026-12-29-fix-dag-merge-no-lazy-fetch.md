<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): DAG merge and landing steps fetch no missing object

## Overview

Every git step of a multi-parent merge, of the combined output's landing and of the plan's brick probe now runs with
git's global `--no-lazy-fetch` option, and so do the one-task probes. In a partial clone, a step that needs an object
the clone lacks fails instead of fetching it.

## Motivation

1. In a partial clone git fetches an object it lacks from the promisor remote when a step needs it. The merge and
   landing steps run in the run's own repository, so they now read only what it holds.

## Changes in Detail

1. `dag-merge-git/no-lazy-fetch-args` holds `--no-lazy-fetch`. `run-git`, which runs every merge, landing and
   brick-probe step, passes it among git's global options. Git then sets `GIT_NO_LAZY_FETCH` for the git processes it
   starts too, such as the checkout `worktree add` runs.
2. `dag-one-task/git-output` passes it in the probes' git argv.
3. A git older than 2.45 does not know the option and exits 129. `dag-merge-git/git-too-old` marks that result
   `:git/too-old?` and gives it the `:dag.merge/git-too-old` text, which names the git the steps need. A merge's first
   git call is the parents' `rev-parse`, so it fails with `:anomalies/dag-multi-parent-branch-unresolvable`, whose
   message is then that text. A landing's first is `merge-base`, so it fails with `:dag/combined-no-base`, whose
   message carries it. A probe that git refuses answers nil, so the run keeps its own checks on the combined tree.
4. `mf doctor`'s optional `Git --no-lazy-fetch` check already reports such a git. Its hint now names the DAG merge
   and landing steps beside the PR fix and rebase pushes, which already need git 2.45 (`release/push-commit!`).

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
   fetched through any transport. A merge worktree whose files are missing (814 ms), a merge that needs the second
   parent's file (1110 ms), a landing that needs a new file (761 ms), and the brick probe in a clone without trees
   (620 ms). They start git processes, so they are under `projects/miniforge/test`. On a git older than 2.45 they
   return without asserting. The first row also shows the option reaching a git process that git starts: `worktree
   add` runs its checkout as a separate `git reset --hard`, and the blob stays missing.
2. `dag-merge-git-test` and `dag-one-task-test`: the merge step's git, bounded or not, and each probe carry
   `--no-lazy-fetch` before the step; a git that refuses the option gives `:dag.merge/git-too-old`, also as the
   message of the merge's first failure, and any other failure keeps git's own text.
3. Those namespaces with `dag-combined-output-integration-test`, `merge-parent-branches-integration-test`, the config
   programs and hooks integration tests and `dag-plan-bricks-test`: 87 tests, 369 assertions, 0 failures.
4. Four mutants, each killed: `run-git` without the option (by the four project rows and the argv rows), the probes
   without it (by the probe argv row), `git-too-old` passing git's text through, and the merge's first anomaly
   blaming the branch on such a git (both by the git-too-old rows).

## Limits

1. On a git older than 2.45 every DAG merge and landing step fails with `:dag.merge/git-too-old`, as the PR fix and
   rebase pushes already do; `mf doctor` reports such a git.
2. On such a git a one-task probe answers nil without a message, so the run keeps its own checks on the combined
   tree.
3. On such a git the plan's brick probe reads every brick as absent, without a message: an extra ordering edge.

## Size

195 reportable lines in five commits, under the 600-line budget.

## Checklist

- [x] No merge, landing or probe step fetches a missing object
- [x] Each failure a partial clone gives is stated
- [x] Each behaviour change has a test, and a mutant each test kills
