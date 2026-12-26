<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): the DAG's combined output and a local child's acquisition keep the run's deadline

## Overview

PR #3338, which this PR is stacked on, bounds the runs a DAG starts by
their parent's deadline (N11 §2.2). Copilot's review of #3338 found two
steps that run outside that bound. Both are on main, not made by #3338,
so they are fixed here:

1. A successful DAG merges its leaf tasks' branches
   (`dag-combined-output/combine!`) and lands the merge in the run's
   checkout (`execution-dag/apply-dag-success` through `land!`). Both
   ran git with no bound. Now both run their git steps under the run's
   deadline (`merge-git/*deadline-ms*`), as a multi-parent task's merge
   does since #3338.
2. `runner-environment/acquire-execution-environment!` passed
   `:deadline-ms` to the executor only for a governed run. A local child
   with an inherited deadline acquired its worktree with none. Now the
   deadline goes to the executor whenever the run has one. A run with
   no deadline acquires as before.

## Motivation

A git step that hangs, in the combined merge or its landing, held the
parent run past its deadline, and so did a local child's worktree
acquisition. #3338 binds the deadline for the merges a task needs before
it starts. The combined output's merge and landing run after the DAG
finishes, outside that binding.

## Changes in Detail

1. `dag-combined-output/combine!` binds `merge-git/*deadline-ms*` to
   its context's `[:execution/time-limit :deadline-ms]` around
   `dag-merge/merge-parent-branches!`.
2. `execution-dag/apply-dag-success` binds it to the run's deadline
   around `dag-combined/land-combined!`.
3. `land!` writes its patch to a temporary file
   (`git diff --output=<file>`) and applies it from that file
   (`with-patch-file`, which deletes the file after). Before, it read the
   patch as bytes (`:out-enc :bytes`) and gave it to `git apply` on
   stdin (`:in`). Those are `clojure.java.shell/sh` options:
   `merge-git/run-git` under a deadline runs git through
   `subprocess/run-bounded`, which takes git's arguments only. The
   `run-git` and `*deadline-ms*` docstrings say so.
4. `acquire-execution-environment!` adds `:deadline-ms` to the
   env-config whenever the run has a deadline, in either mode. A
   top-level local run has none, so its acquisition is unchanged. On
   main the worktree executor does not read `:deadline-ms`; PR #3352
   makes worktree provisioning end by it.
5. This is a behavior change for a local run that has a deadline, and
   it reverses a test of #3328's. `runner-time-limit-test`'s
   `a-worktree-gets-no-deadline-test` checked that a local run's
   worktree gets no `:deadline-ms` even when the run has one. It is now
   `test-a-worktree-gets-the-runs-deadline-only-when-the-run-has-one`:
   with a deadline, the worktree's env-config carries it; with none, it
   has no `:deadline-ms`.

## Testing Plan

Run with a temporary `MINIFORGE_HOME` and a CI-like git config
(`GIT_CONFIG_NOSYSTEM=1`, `GIT_CONFIG_GLOBAL` set to a file).

1. `dag-combined-output-deadline-integration-test` (new, project test:
   it merges real branches). With a deadline an hour away, two leaves
   merge and both files land. With a passed deadline, the merge's git
   steps do not run and the output is not ready. With a merged output
   and a passed deadline, nothing lands and the run fails.
2. `runner-time-limit-test`,
   `test-a-worktree-gets-the-runs-deadline-only-when-the-run-has-one`:
   a local acquisition with a deadline gives the worktree's env-config
   that deadline, and one with none gives it no `:deadline-ms`.
3. The namespaces these changes reach: `dag-combined-output-test` (every
   landing case, now through the patch file),
   `dag-merge-deadline-integration-test`, `runner-environment-test`,
   `acquisition-deadline-test`, `run-deadline-inheritance-test`,
   `runner-preparation-test`, `resume-restore-test`,
   `runner-environment-runtime-config-test`,
   `runner-environment-selection-failure-test` and
   `merge-parent-branches-integration-test`.
4. Mutants, each must be caught: `combine!` without the deadline, the
   landing without it, `git apply --check` reading the patch on stdin,
   the deadline passed only for a governed run, and `:deadline-ms` added
   with no deadline.
5. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.

Results:

1. The 12 namespaces of items 1 to 3 ran 90 tests with 311 assertions,
   0 failures and 0 errors. The two new project tests take 1.6 s and
   1.9 s; they merge real branches, which is why they are under
   `projects/miniforge/test`. The worktree test takes 3 ms.
2. Each mutant was caught: `combine!` without the deadline, 2
   failures; the landing without it, 3; `git apply --check` on stdin, 3
   (it fails before the deadline too, since `run-bounded` passes no
   stdin); the deadline only for a governed run, 1; `:deadline-ms` with
   no deadline, 1.
3. clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files` passes and
   changes no file.

## Deployment Plan

No configuration change. Merge after #3338, into the branch it targets
then. A run with no deadline behaves as before.

## Related Issues/PRs

1. PR #3338: bounds a DAG's task runs by the parent's deadline. Its
   review threads on `dag_sub_workflow.clj` found both gaps.
2. PR #3328: gives a governed run its deadline (N11 §2.2).
3. PR #3352: ends worktree provisioning by env-config's `:deadline-ms`.
4. N11 §2.2, Capsule Boundaries, Time.

## Checklist

1. [x] Tests for each change, with mutants.
2. [x] clj-kondo and stratum lint pass on the changed files.
3. [x] No user-facing text added; the deadline refusal reuses
   `:dag.merge/git-deadline-passed`.
4. [ ] CI green.
5. [ ] Copilot review addressed.
