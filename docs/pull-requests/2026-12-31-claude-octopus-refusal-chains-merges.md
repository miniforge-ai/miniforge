<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(dag): an octopus merge that gives up merges its parents in two-parent steps

## Overview

A DAG task with three or more parents merges them with `:git-merge`, the
default strategy, which runs git's octopus strategy. Octopus gives up on a
content conflict unless the last parent caused it. Git then exits 2, puts
the worktree back, and leaves no conflict markers. The merge code reads a failed merge with no unmerged
entries as a git failure, not a conflict. So the task failed with
`git merge failed (non-conflict): 2`, and the resolution sub-workflow never
saw the conflict.

Now, when octopus gives up, the same parents merge again as two-parent steps
in declaration order, the way `:sequential-merge` merges them. A conflict
stops at its step with conflict markers, and the resolution sub-workflow
resolves it as it does a two-parent conflict. The parents after that step
then merge onto the resolution commit.

## Motivation

In a dogfood run, a task had three parents, and two of them edited the same
file. The task failed on the merge, with no resolution attempt.

The spec lists this case among its test additions, in §9 of
`specs/informative/I-DAG-MULTI-PARENT-MERGE.md`. The case is "Octopus
refuses on conflict". Its expected result: "Triggers resolution
sub-workflow with conflict info, NOT a hard failure to a human." §4.1 gives
the conflict to the resolution sub-workflow. For an octopus refusal on a
criss-cross history, §10.3 chains two-parent merges in declaration order.
This change chains them for any refusal, since git reports each one the
same way: exit 2 and no markers.

A conflict with the last parent was already handled. Octopus leaves its
markers there and exits 1, so resolution runs on the whole merge. With
git 2.56, octopus also merged a criss-cross history of disjoint files without
refusing.

## Changes in Detail

| File | Change |
|------|--------|
| `components/workflow/src/ai/miniforge/workflow/dag_merge_exec.clj` | `octopus-refused?`: a `:git-merge` over 3+ parents that failed with exit 2 and no unmerged entries. `run-sequential-merge!`'s docstring now says its anomalies carry the strategy the plan asked for |
| `components/workflow/src/ai/miniforge/workflow/dag_merge_attempt.clj` | `run-merge!` merges the parents in two-parent steps when octopus refused. Docstrings of `run-merge!`, `merge-rest-after-resolution!` and `attempt-resolution!` cover a conflict at a step of a `:git-merge` |
| `components/workflow/src/ai/miniforge/workflow/dag_merge_anomaly.clj` | `merge-fatal-anomaly`'s docstring names the octopus case, which `run-merge!` retries first |
| `components/workflow/test/ai/miniforge/workflow/dag_merge_exec_test.clj` | `octopus-refused?` over the anomalies a `:git-merge` returns: a refusal, the same exit from two parents, a fatal git error, and a conflict with markers |
| `components/workflow/test/ai/miniforge/workflow/merge_parent_branches_integration_test.clj` | Two tests on a real repository. Three parents with disjoint files make one octopus commit with three parents. Three parents where two conflict reach resolution at step 1 and merge the third onto the resolution commit |
| `docs/pull-requests/2026-12-31-claude-octopus-refusal-chains-merges.md` | This doc |

A merge that falls back reports `:strategy :git-merge`, as the plan asked.
Its commit has two parents, the resolution commit or the previous step and
the last parent. The resolution prompt prints the strategy but does not
branch on it.

## What this leaves out

§10.3 also asks for a `:dag/multi-parent-recursive-fallback` log entry. The
merge code reads its logger from `:logger`, which a standard run's task
context does not carry. The run's logger is under `:execution/logger`, and
the DAG orchestrator keeps its own logger out of the task context.
Wiring a logger into the merge is a change of its own.

The chained steps use git's default two-parent strategy, `ort`, as
`:sequential-merge` does. §10.3 says "recursive", which `ort` replaced as
git's default.

## Testing Plan

- [x] `merge-parent-branches-integration-test`, `dag-merge-exec-test`,
  `dag-merge-git-test`, `merge-resolution-test`,
  `merge-resolution-agent-test`, `dag-merge-capsule-anomaly-test` and
  `dag-merge-program-keys-test`: 55 tests, 352 assertions, 0 failures.
- [x] On main's code, the conflict test fails with
  `git merge failed (non-conflict): 2`. The disjoint-files test passes on
  main too; it covers the octopus path the fallback must leave alone.
- [x] clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files`: no findings.
  cljfmt: no changes.
- [x] The merge tests need git 2.45 or later for `--no-lazy-fetch`; they ran
  with git 2.56.

## Deployment Plan

None.

## Related Issues/PRs

None.

## Checklist

- [x] Tests ship with the change
- [x] No new layer in a changed file
