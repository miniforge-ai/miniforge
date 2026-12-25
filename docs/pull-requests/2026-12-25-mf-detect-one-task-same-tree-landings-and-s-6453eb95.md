<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# perf(workflow): a run does not verify one task's work a second time

**Branch:** `mf/detect-one-task-same-tree-landings-and-s-6453eb95`
**Base:** `main`

## Overview

When one task's branch holds everything a run's tasks built, and that task
opened a pull request, the run skips its own verify. The task's verify has
already run on the same tree.

## Motivation

Each task of a plan runs its own pipeline, verify included, and opens a pull
request. The run then puts the tasks' combined changes in its checkout and
runs verify on them. With one task, or a chain of tasks that ends in one, that
is the tree the last task's verify passed on. In the run for issue #3058 both
trees were the same, and the second verify took 25.9 of the run's 56.8
minutes.

## Changes in Detail

| File | Change |
|------|--------|
| `workflow/dag_combined_output.clj` | `land!` adds `:combined/one-task? true` to its result when `one-task?` holds: the combined output has one leaf, the merge base of its commit and the checkout is the checkout's `HEAD`, and the checkout has no uncommitted change. One git command is added, `git status`, which gives both. When it fails, the work lands without the mark. |
| `workflow/execution_dag.clj` | `apply-dag-success` keeps the mark on the context as `:execution/dag-one-task? true`. |
| `workflow/execution_lifecycle.clj` | `skipped-after-dag?` accepts `:skip-after-dag? :one-task`: the phase is skipped when the tasks opened pull requests and the context has the mark. `true` means what it did. |
| `canonical-sdlc-v2.0.0.edn` | verify has `:skip-after-dag? :one-task`. |
| `docs/user-guide/phases.md` | Says when the run's verify is skipped. |
| `dag_combined_output_integration_test.clj` | Moved from the component to `projects/miniforge/test`: each of its tests runs git and takes more than 100 ms. |
| `work/` | The spec is filed under `work/done/`. |

Miniforge wrote the first version from the spec. The review of it changed
these:

1. The guide said a plan with several tasks always verifies again. A chain of
   tasks has one leaf and does not.
2. No test covered the mark's way from `land!` to the context, a failing git
   command, or the pipeline's own flag.
3. The new tests had copies of the pipeline and of two helpers. They use the
   existing ones.
4. An uncommitted change in the run's checkout did not stop the skip, though
   the task had not verified it (found by Copilot).

## Testing Plan

1. `dag_combined_output_integration_test`, with real git: one task, a chain of
   two and a task that changed nothing are marked. Two leaves, a checkout with
   a commit the task's branch lacks, an edited file, a new one or a moved
   submodule, and a failing `git status` are not.
2. `dag_delivered_run_test`: with the mark and a pull request, verify is
   recorded as skipped. With the mark and no pull request, verify, review and
   release run. The existing tests cover a run without the mark, which enters
   verify.
3. `loader_integration_test`: the shipped canonical-sdlc pipeline has
   `:one-task` on verify and `true` on review and release.
4. These three files pass under Babashka: 34 tests, 126 assertions. CI runs
   them on the JVM.
5. Seventeen breakages of the conditions, the marks and the pipeline flag each
   fail at least one of these tests.

## Deployment Plan

None. A run that started before this change verifies as it did. A resumed run
whose checkpoint has no mark verifies again.

## Related Issues/PRs

1. #3058 is the issue whose run was measured.

## Checklist

- [x] Adversarial review of the full diff
- [x] Rules review against `standards/miniforge`
- [x] Tests added, and each seen to fail on a breakage
- [x] User guide updated
