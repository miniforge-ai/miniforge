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
| `workflow/dag_one_task.clj` | New. `verified-tree?` says whether what lands is the tree one task's checks ran on. The checkout has to be at the merge base with no change of its own, and the commit that lands has to hold implement's work and no later phase's. It reads `git status`, `git ls-files -v` and the commit's `Miniforge-Phase` trailers, with `core.fsmonitor` off. When one of them fails, the answer is no. |
| `workflow/dag_combined_output.clj` | `land!` adds `:combined/one-task? true` to its result when `verified-tree?` holds. Both `git apply` commands pass `--whitespace=nowarn`. |
| `workflow/dag_sub_workflow.clj` | `task-sub-opts` gives each task the run's `:policy-packs`. |
| `workflow/execution_dag.clj` | `apply-dag-success` keeps the mark on the context as `:execution/dag-one-task? true`. |
| `workflow/execution_lifecycle.clj` | `skipped-after-dag?` accepts `:skip-after-dag? :one-task`: the phase is skipped when the tasks opened pull requests, the context has the mark and the run is not governed. `true` means what it did. `execute-phase-lifecycle` takes the mark away when a phase runs. |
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
5. A caller that supplies its own policy packs had them evaluated by the run's
   gates and not by its tasks', which used the shipped pack. Skipping the
   run's verify would have skipped those rules (found by Copilot).
6. With `apply.whitespace=fix` in git's config, the landing rewrote trailing
   whitespace in added lines, so the checkout differed from the task's tree.
   With `error` it refused the landing (found by Copilot).
7. `git status` starts the program `core.fsmonitor` names, and a task's
   worktree shares the config that sets it with the host. The other git
   commands of the landing do not start it (found by Copilot).
8. The tasks do not get the run's execution mode, so a governed run could have
   skipped the only verify that runs in a capsule. It verifies as it did.
   #3351 gives the tasks the mode (found by Copilot).
9. The mark outlived a phase that ran after the landing. In canonical-sdlc
   verify comes right after the tasks, and a failed phase ends the run, so
   this needed a pipeline with another phase in between (found by Copilot).
10. A task's phase after verify can change files, and its boundary commit puts
    them on the task's branch. canonical-sdlc has no such phase, but a
    pipeline with a formatter after verify does (found by Copilot).
11. `git status` does not report an edit to a file marked `assume-unchanged` or
    `skip-worktree` (found by Copilot), or a mode change with
    `core.fileMode=false`.
12. The check for exactly one leaf is gone. A merge of two tasks' branches has
    no phase trailer, so the new check refuses it. The old one also refused a
    second task that changed nothing.

## Testing Plan

1. `dag_combined_output_integration_test`, with real git.
   1. Marked: one task, a chain of two, a task that changed nothing, and two
      leaves of which one changed nothing.
   2. Not marked: two leaves with work, and a branch whose last commit holds a
      later phase's work or names no phase.
   3. Not marked: a checkout with a commit the task's branch lacks, an edited
      file, a new one, a changed mode, a moved submodule, or an edit hidden by
      either index flag, in the repository or in a submodule.
   4. Not marked: a failing `git status`, `git ls-files` or `git log`.
   5. With `apply.whitespace` set to `fix` or `error`, the committed bytes
      land. A configured `core.fsmonitor` program is not started.
2. `dag_delivered_run_test`: with the mark and a pull request, verify is
   recorded as skipped. With the mark and no pull request, verify, review and
   release run. In a governed run, and after another phase ran, verify runs.
   The existing tests cover a run without the mark, which enters verify.
3. `loader_integration_test`: the shipped canonical-sdlc pipeline has
   `:one-task` on verify and `true` on review and release.
4. `dag_resilience_execution_test`: a task gets the run's policy packs, an
   empty list included, and no key when the run has none.
5. These four files pass under Babashka: 59 tests, 199 assertions. CI runs
   them on the JVM.
6. Thirty-four breakages of the conditions, the marks, the pipeline flag, the packs
   and the git options each fail at least one of these tests.

## Deployment Plan

None. A run that started before this change verifies as it did. A resumed run
whose checkpoint has no mark verifies again.

## Related Issues/PRs

1. #3058 is the issue whose run was measured.
2. #3351 gives a run's tasks its execution mode.

## Checklist

- [x] Adversarial review of the full diff
- [x] Rules review against `standards/miniforge`
- [x] Tests added, and each seen to fail on a breakage
- [x] User guide updated
