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
reported under more than one action was listed under each.

`merge-task-changes` now gives every reported path one action.

## Motivation

Dogfood finding 57, run 15:

- A file created in an earlier round and committed by phase-boundary
  persistence is `A` in the task diff. Edited in the next round, the
  snapshot shows it modified in the worktree.
- `:code/files` listed it twice, once as `:create` and once as `:modify`.
  The reviewer reported the duplicate.
- A base file deleted in a commit and re-created untracked got both
  `:delete` and `:create`.
- A file `git rm`ed and re-created before a commit is `D` and `??` in the
  snapshot, so it too got both `:delete` and `:create`.

## Changes in Detail

1. **`agent/file_artifacts.clj`.**
   - Layer 0, `path-action`: the one action for a path, from two facts.
     - Gone: either source deletes it and the snapshot does not re-create
       it. A staged deletion beside an untracked file of the same name is
       a replacement, not a removal.
     - In the base: the diff modifies or deletes it, or neither source
       creates it.
     - A gone path is a delete. A path still there is a modify if it was in
       the base and a create if not.
   - Layer 1, `merge-task-changes`: puts every path either source reports
     where `path-action` puts it. A path one source reports once keeps that
     action.
   - `worktree-changed-paths` and `worktree-changed-paths-via-executor` call
     `merge-task-changes` in place of `merge-changed`, which had no other
     caller and is removed.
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
- With no task base, the diff is empty. A file `git rm`ed and re-created
  is then a create, though HEAD had it.

## Testing Plan

1. **New `file-artifacts-task-changes-test`.**
   - `committed-then-edited-file-is-one-create`: a real temp git repo with
     hooks off. A round commits `a.clj` and the next edits it.
     `collect-worktree-files dir [base]` gives one `:create` entry with the
     edited content.
   - `base-file-deleted-then-recreated-is-one-modify`: a round `git rm`s a
     base file and commits, then re-creates it untracked. This gives one
     `:modify` entry.
   - `base-file-replaced-before-commit-is-one-modify`: a base file removed
     with `git rm` and re-created with no commit between gives one
     `:modify` entry with the new content.
   - `round-file-replaced-before-commit-is-one-create`: a file an earlier
     round committed, then `git rm`ed and re-created, gives one `:create`.
   - `capsule-committed-then-edited-file-is-one-create`: an executor stub
     whose diff adds `src/a.clj` and whose `git status` shows it modified
     in the worktree gives one `:create` entry.
   - `capsule-base-file-replaced-before-commit-is-one-modify`: an executor
     stub whose diff deletes `src/b.clj` and whose `git status` shows it
     deleted and untracked gives one `:modify` entry.
   - All six fail on `main`. The three replaced-before-commit tests fail on
     this PR's first commit.
2. **Mutations, each caught.**
   - Both call sites back to a per-action union: 6 failures.
   - Only the executor call site reverted: 2 failures.
   - Gone ignoring a re-creation: 4 failures.
   - In the base ignoring the diff's delete: 3 failures.
   - In the base ignoring the snapshot's create: 1 failure.
3. The file-artifacts, curator and implementer suites pass: 136 tests, 516
   assertions.
4. `bb pre-commit` passes with `MINIFORGE_STRATUM_BUDGET_MODE=warn` on each
   commit. Its only finding is SL003 on `file_artifacts.clj`. Commit
   budgets: 117 and 84 of 200 lines.

## Review

Copilot's first review found that a base file `git rm`ed and re-created
before a commit (`D` and `??` in the snapshot) became a delete, which
dropped the new content. On `main` it was a delete and a create. Now
`path-action` reads a re-created path as still there, and
`merge-task-changes` resolves every reported path, not only those both
sources report. That also fixes the same case for a file an earlier round
created.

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
