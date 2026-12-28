<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(workflow): remove the DAG's sub-worktree copy step, which never ran

## Overview

After a successful DAG, `apply-dag-success` called
`execution-dag-sync/merge-sub-worktree-changes!` with the `:worktree-paths`
that `dag-finalize` collected from the task results. It was meant to copy
each task's changes into the run's checkout so the phases after the DAG
would find them. It never copied anything:

- `dag-task-execution` put each sub-workflow's worktree path on the
  workflow result, under `:worktree-path`.
- `workflow-result->dag-result` builds the DAG result from that map and
  keeps only the task's id, description, status, artifacts, metrics, pull
  request and branch, so the path is dropped.
- `dag-finalize` reads `[:data :worktree-path]` from the DAG results, finds
  none, and leaves `:worktree-paths` out. `apply-dag-success` then copied
  from no worktrees, and its `:sync-sub-worktrees-failed` branch never fired.

Had a path arrived, the copy would still have missed the work: it took only
the changes a sub-worktree had not committed (`git diff --name-only HEAD`
and untracked files), and each task's sub-workflow commits its work at
every phase boundary (`persist-workspace-at-phase-boundary!`).

This change deletes the step and everything that only it used.

## Motivation

No-dead-code (dewey 008). The step reads as if it delivers the tasks' work
to the run's checkout, which it does not, and a reviewer of a change that
does deliver that work has to rule the old path out first.

## Changes

| File/Area | Change |
|-----------|--------|
| `execution_dag_sync.clj` | Deleted. |
| `execution_dag.clj` | `apply-dag-success` no longer calls the copy or checks its result; the `anomaly` and `execution-dag-sync` requires and the docstring lines about the copy go. |
| `dag_task_execution.clj` | The successful task result no longer carries `:worktree-path`. |
| `dag_finalize.clj` | No longer collects `:worktree-paths` from the results or adds it to the DAG result. |
| `messages/en-US.edn` | `:dag.sync/git-failed` and `:dag.sync/apply-failed` removed; nothing else uses them. |
| `runner_extended_test.clj` | The tests that called the copy directly are removed. |
| `dag_delivered_run_test.clj` | The test of a failed copy and its fixture are removed. |
| `dag_success_next_phase_test.clj`, `dag_terminal_checkpoint_test.clj` | Fixtures drop the empty `:worktree-paths`. |

No behavior changes: the copy ran on an empty list in every run.

## Testing

- The workflow component's full test suite passes.
- `clj-kondo` and stratum lint are clean on every changed file.
- No reference to the removed namespace, functions, message keys or log
  event is left outside `docs/pull-requests`.
