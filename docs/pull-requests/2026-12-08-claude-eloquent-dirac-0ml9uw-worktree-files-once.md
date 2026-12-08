<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): a worktree artifact lists each changed file once

## Overview

`collect-worktree-files` and `collect-worktree-files-via-executor` build the
implement artifact from two sources: the task diff (`git diff --name-status
<base>` against the working tree) and the current `git status` snapshot.
They joined the two with `merge-changed`, a per-action set union. A path
that the two sources report under different actions was listed under both.

`merge-task-changes` now joins them so that each path has one action.

## Motivation

Dogfood finding 57, run 15:

- A file created in an earlier round and committed by phase-boundary
  persistence is `A` in the task diff. Edited in the next round, the
  snapshot shows it modified in the worktree.
- `:code/files` listed it twice, once as `:create` and once as `:modify`.
  The reviewer reported the duplicate.
- A base file deleted in a commit and re-created untracked got both
  `:delete` and `:create`.

## Changes in Detail

1. **`agent/file_artifacts.clj`.**
   - Layer 0, `path-action`: the one action for a path both sources
     report. The base decides create: a path the diff adds was not in the
     base. The working tree decides delete: a path the snapshot deletes is
     gone. Any other path was in the base and is still there, so it is a
     modify.
   - Layer 1, `merge-task-changes`: paths only one source reports keep that
     source's action (`merge-changed`, as before). Paths both report go
     where `path-action` puts them.
   - `worktree-changed-paths` and `worktree-changed-paths-via-executor` call
     `merge-task-changes` in place of `merge-changed`.
2. **Stratum budget: option A, warn mode.** `file_artifacts.clj` spans 6
   layers on `main` (SL003, max 3). The commit uses
   `MINIFORGE_STRATUM_BUDGET_MODE=warn` and adds no layer.
   - Option B was to split the namespace first in its own PR. That moves
     about 280–300 lines and needs `MINIFORGE_COMMIT_BUDGET_OVERRIDE`, so it
     trades one override for another and puts a mechanical move ahead of a
     bug fix. The split remains worth doing as its own refactor.

Limits:

- `collect-written-files` (the per-session path, which diffs two
  snapshots) is unchanged. It has no task diff to merge.

## Testing Plan

1. **New `file-artifacts-task-changes-test`.**
   - `committed-then-edited-file-is-one-create`: a real temp git repo with
     hooks off. A round commits `a.clj` and the next edits it.
     `collect-worktree-files dir [base]` gives one `:create` entry with the
     edited content.
   - `base-file-deleted-then-recreated-is-one-modify`: a round `git rm`s a
     base file and commits, then re-creates it untracked. This gives one
     `:modify` entry.
   - `capsule-committed-then-edited-file-is-one-create`: an executor stub
     whose diff adds `src/a.clj` and whose `git status` shows it modified
     in the worktree gives one `:create` entry.
   - All three fail on `main`.
2. **Mutations, each caught.**
   - Both call sites back to `merge-changed`: 3 failures.
   - The diff's delete winning over the snapshot's: 1 failure.
   - Only the executor call site reverted: 1 failure.
3. The file-artifacts, curator and implementer suites pass: 133 tests, 513
   assertions.
4. `bb pre-commit` passes with `MINIFORGE_STRATUM_BUDGET_MODE=warn`. Its
   only finding is SL003 on `file_artifacts.clj`. Commit budget: 117 of 200
   lines.

## Deployment Plan

Ships with the next build. No configuration or data migration.

## Related Issues/PRs

- Base branch: `main`. No dependencies.
- Companion fix for dogfood finding 55 (stale-references reads code only):
  #2680 (merged).

## Checklist

- [x] Regression tests reproduce the run-15 duplicate and the delete/create
  pair
- [x] Mutation check of both call sites and the action precedence
- [x] No new layer in an over-budget file; warn mode disclosed
- [x] Commit and PR budgets checked
