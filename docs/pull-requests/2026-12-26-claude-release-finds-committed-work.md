<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(release): a run whose plan ran a DAG releases the tasks' committed work

## Overview

When implement records no files and the worktree is clean, release now
releases the files the task branch committed beyond its base. Until now it
threw `:release/zero-files` in that case unless implement reported
`:already-implemented`. A run that opens no pull requests (`--no-pr`) and
whose plan ran a DAG reaches release this way, so after every task passed,
it failed with zero files.

## Motivation

When a DAG's tasks open no pull requests, the run verifies, reviews and
releases their combined work itself (`execution-lifecycle/skipped-after-dag?`
skips those phases only when the tasks opened pull requests).
`execution-dag/apply-dag-success` lands the combined work in the run's
worktree uncommitted. When implement is the pipeline's next phase, it records
an implement result with `:status :success` and no artifact. The plan phase's
boundary commit then commits the landed work, so the worktree is clean when
release starts.

Release found its files in three places, in order:

1. the `:code/file-paths` on implement's artifact (there is none);
2. the worktree's dirty files (there are none);
3. the files the task branch committed beyond its base. Only `enter-release`'s
   skip probe looked here, and it runs only when implement reports
   `:already-implemented`, `:already-satisfied` or no status.

Release therefore threw `:release/zero-files`, a terminal failure, on a
branch whose one commit held every task's work. Review read the same work
without trouble: `review-task/resolve-implement-artifact` falls back to the
worktree's files against the task's base refs.

## Changes in Detail

1. **`release-state/build-workflow-state` uses `skip-probe` when enter-release
   ran none.** When implement's recorded files give nothing, it takes the
   worktree's dirty files, or when there are none, the files the task branch
   committed beyond its base. This is the scan enter-release already runs
   for an `:already-implemented` implement. When enter-release ran that scan,
   its result is used as before, and when there is nothing to release the
   phase still throws `:release/zero-files`.
2. **`build-workflow-state` moves to a new layer 2**, since it now calls
   `skip-probe`, a layer 1 function in the same namespace. Its docstring's
   second step and `skip-probe`'s docstring say what the scan is used for.

The release executor already handles a clean worktree whose branch holds the
work as commits: `step-commit` uses HEAD as the release commit when there are
commits beyond the base and nothing to stage (`:preexisting-commits`).

One behavior changes besides the fix. Before, a `:success` implement with no
recorded files on a clean worktree threw `:release/zero-files` and stopped
there. Now, if the scan of committed files fails, the phase throws that
scan's `:release/git-status-failed` error instead, which the release error
handler retries.

## Testing Plan

- `release-committed-work-test` has two new tests:
  - Implement `:success` with no recorded files, on a clean worktree whose
    branch committed one file beyond its base, releases that file.
  - Implement `:success` on a clean worktree at its base still throws
    `:release/zero-files`.
- The release test namespaces (`release-committed-work-test`,
  `release-file-scan-test`, `release-test`, `artifact-persistence-test`,
  `release-checking-commits-test`, `release-resume-base-test`): 86 tests,
  424 assertions, 0 failures. Five of these tests use non-ASCII file names
  and need a UTF-8 locale (`LANG=C.UTF-8`). Without one they fail on main
  as well.
- When the dirty-file scan is put back in place of `skip-probe`, the first
  new test throws `:release/zero-files`.
- stratum-lint and clj-kondo report nothing on the changed files.
- The pre-commit hook's test run.

## Deployment Plan

Nothing to configure. The fix takes effect for runs started from a checkout
that includes it.

## Related Issues/PRs

- miniforge-ai/miniforge#3319 added `--no-pr`, under which a run releases
  its DAG's work itself.
- miniforge-ai/miniforge#3220 lands the tasks' combined work in the run's
  worktree for the phases after the DAG.

## Checklist

- [x] Release finds committed work when implement recorded no files
- [x] Regression tests for the fix and for the zero-files case it keeps
- [x] Mutation check of the new test
