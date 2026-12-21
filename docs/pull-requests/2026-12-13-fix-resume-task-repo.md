<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: Resume a run in the repository it was started in

## Overview

`mf resume <id>` (and `mf run --resume <id>`) now cuts the resumed run's worktree from the repository the run was
started in. Before, it used the repository of the directory the resume was launched from.

## Motivation

PR #2543 made a spec run use the spec's repository. A resume of that run passed the runner no `:repo-path`, so the
runner used its default, `"."`. Resuming from another repository's checkout then went one of two ways:

1. A run with a workspace checkpoint was refused: its checkpoint commit is not in that other repository.
2. A run without one went on, with its worktree and task branch in the other repository.

## Changes in Detail

1. `bases/cli/.../commands/resume.clj`: a new `run-repository` picks the repository, and `resume-workflow` passes
   it to the runner. It takes the first of these that exists:
   1. the repository recorded in the run's checkpointed snapshot
      (`[:execution/environment-metadata :repo-path]`);
   2. the repository holding the spec the run started from, for a run whose snapshot was not restored;
   3. the working directory's repository, as before.
2. `resume_spec_drift_test.clj`: unit tests for the three cases, and for a rewind (`--from-phase`), which drops the
   snapshot.
3. `resume_repo_worktree_integration_test.clj`: a run is started in one repository, fails, and is resumed from
   another.
4. `repo_worktree_support.clj`: the set-up shared by this test and `spec_repo_worktree_integration_test.clj`. It moved
   out of the latter, whose assertions are unchanged.

### Behavior changes

1. A run started before PR #2543 recorded `"."`. It still resumes in the working directory's repository.
2. A run whose recorded repository no longer exists (a removed linked worktree, for example) is refused, and the
   error names the missing path. Before, it used the working directory's repository.
3. Governed resumes are refused before this code runs, as before.

## Testing Plan

1. `resume-repo-worktree-integration-test` runs and resumes a one-phase workflow through the real runner, checkpoint
   store and worktree executor, in temp repositories. With the old `resume.clj`, the resume is refused because the
   checkpoint commit is not in the working directory's repository. With the change, all 6 assertions pass.
2. `spec-repo-worktree-integration-test` passes on the shared set-up: 10 assertions, as before.
3. The five resume unit test namespaces pass: 45 tests, 178 assertions. With `run-repository` stubbed out, 4
   assertions of the new tests fail.
4. Acquiring a worktree from a path that does not exist throws, naming the path.

Not tested: a real `mf resume` with an LLM.

## Deployment Plan

Ships with the next CLI build. No config or data migration.

## Related Issues/PRs

1. PR #2543 fixed the spec's own run, and PR #2959 its plan's tasks. PR #2959 listed this case as not covered.
2. The plan-file fix (`fix/plan-file-task-repo`) is stacked on this PR, because its test uses the shared set-up.

Not in this PR: a resumed run with no workspace checkpoint is cut from `main`, whatever branch the run was started
from.

## Checklist

- [x] Regression test fails on main and passes here
- [x] clj-kondo and stratum-lint clean on changed files
- [x] Base branch: `main`; depends on nothing
