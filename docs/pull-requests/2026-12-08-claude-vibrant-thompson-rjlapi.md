<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): multi-parent merge keeps every parent, in plan order, with the plan's strategy

## Overview

Three gaps in the multi-parent DAG merge path (spec
`specs/informative/I-DAG-MULTI-PARENT-MERGE.md`), fixed in this order:

1. A `:sequential-merge` whose step conflicts now merges the parents after
   that step once the conflict is resolved. Before, the resolution commit
   was published as the merged base, and the later parents were dropped.
2. A DAG task's `:task/deps` is a vector in the plan's declaration order,
   the order the merge hands the parents to git (spec §3.1). A set of
   dependencies is sorted by `str` of each task id. Before, `validate-deps`
   and creator wiring built a set, so the parents merged in hash order.
3. `plan->dag-tasks` forwards `:task/merge-strategy`, so a plan can select
   `:sequential-merge` (spec §4.4, §7.5). Before, the key was dropped and
   every plan merged with `:git-merge`.

## Motivation

`run-sequential-merge!` returned the conflict anomaly of the first step
that conflicted. `attempt-resolution!` ran the resolution sub-workflow on
it, then wrote the namespaced base ref at the resolution commit. That
commit concludes step k only, so parents k+1 onward never merged. The
merge reported success with `:resolved? true`, and the dependent task ran
on a base that lacked their work.

Step 3 alone was tried in miniforge-ai/miniforge#2648 (branch
`claude/dag-task-merge-strategy-1796492477`) and withdrawn: forwarding the
key first would make the unsafe path reachable from a plan. Before this
PR nothing could select `:sequential-merge` from a plan, so no published
base ref was built by the faulty path. This PR fixes the merge, then the
order, then forwards the key.

## Changes in Detail

### 1. Sequential merge resumes after a resolved conflict

- `dag_merge_exec.clj`: `run-sequential-merge!` takes `first-step` and
  merges parents `first-step` through N-1 (step k merges parent k into
  HEAD). A failing step's anomaly carries `:merge/step`.
- `dag_merge_attempt.clj`:
  - `run-merge!` starts the sequence at step 1.
  - `merge-rest-after-resolution!` (new): after a resolved
    `:sequential-merge` conflict at step k, merges from step k+1 on the
    resolution commit. A `:git-merge` conflict has no step, so its
    resolution commit is still the whole merge, as before.
  - `attempt-resolution!` loops: resolve, merge the rest, and if a later
    step conflicts, resolve that one too. Once every parent is in, it
    writes the ref. `:resolution-iterations` is the sum over every
    resolved conflict. Each resolution keeps its own budget
    (`{:max-iterations 5 :stagnation-cap 2}`, spec §10.6), so a
    sequential merge with c conflicting steps can spend up to c budgets.
    A failed resolution returns the unresolvable anomaly, as before; a
    later step's non-conflict failure (merge-fatal, head-read) returns
    that anomaly.
  - `conflict?` (new) names the one failure the resolution sub-workflow
    can fix; `attempt-merge-with-cache!` uses it too.

### 2. Parent order

Decision: keep declaration order through `plan->dag-tasks`, and sort only
a set, as spec §3.1 says. A vector is the plan's stated order (the planner
schema emits `:task/dependencies` as `[:vector uuid?]`); sorting it would
override the plan author's choice, which §4.4 makes meaningful for
`:sequential-merge`. A set has no order, so it is sorted by `str` of each
task id; its iteration order follows the ids' hashes, which have nothing
to do with the plan.

- `dag_plan.clj`:
  - `plan-task->dag-task` normalizes the declared ids, keeps a vector's
    order, and sorts a set's ids by `str`. It sorts the normalized ids, so
    a set of UUID strings in mixed case is ordered by the UUIDs the DAG
    task holds. The ordering is inline: a helper that calls
    `normalize-task-id` would add a fourth layer to the file (SL003).
  - `validate-deps` returns a vector in the given order, without repeats.
  - `wire-stratum-deps` wires stratum N to stratum N-1 in plan order, as a
    vector.
  - `task-defs->forest-shape` no longer sorts: `:task/deps` is already an
    ordered vector.
- `dag_plan_component_deps.clj`: `add-creator-deps` rebuilt every task's
  `:task/deps` from its map of sets, which would undo the order. It now
  appends each added creator after the task's own deps (`with-creators`
  replaces `with-deps`), so a creator edge is the last parent. The
  reachability walk still uses sets.
- `branch-registry/resolve-multi-parent-base` is unchanged. It already
  builds parents in the order of the deps it receives; it was receiving a
  set.
- The spec's §3.1 note on set sorting now points at
  `dag-plan/plan-task->dag-task` instead of `task-defs->forest-shape`.

`:task/deps` stays inside the workflow component: `plan->dag-tasks` is
not exported, and `execute-plan-as-dag` builds its tasks map from its
output. The consumers there were checked: creator wiring appends to it
(above); `dag-merge` and the
sub-workflow call `vec` on it; the DAG loop, finalize and task-execution
code read it as a sequence (`every?`, `some`, `remove`, `empty?`); none
calls `contains?` or a set operation on it. Task execution copies it into
the PR info as `:deps`, which no consumer reads. The dag-executor's run
state (`create-dag-from-tasks`) keeps its own set of deps and is not
built from these tasks. Test fixtures that built `:task/deps` as a set
(orchestrator, resilience execution, finalize, creator wiring,
configurable stop, project orchestrator integration) now build the
producer's shape, a vector (testing standard 400).

### 3. Forward `:task/merge-strategy`

- `dag_plan.clj`: `plan-task->dag-task` copies `:task/merge-strategy`
  when the plan task has it. `dag-merge` reads it, defaulting to
  `:git-merge` when absent.

### Behaviour change

- A plan task with `:task/merge-strategy :sequential-merge` now merges
  sequentially. Plans without the key are unchanged (`:git-merge`).
- A multi-parent task's parents merge in declaration order, so the first
  parent (the worktree's checkout) is the first declared dependency left
  after ancestor collapse. Before, the first parent and the octopus order
  followed the ids' hashes. A creator dependency that creator wiring
  adds comes after the declared ones. The namespaced ref's input key
  depends on
  parent order, so a run resumed across this change can miss the ref
  cache once and merge again.

### Out of scope

- The legacy DAG-format loader (`bases/cli` `plan_executor`
  `normalize-dag-task`) builds `:task/dependencies` as a set of
  deterministic UUIDs and does not copy `:task/merge-strategy`. Its deps
  are sorted by `str` of those UUIDs, and its tasks merge with
  `:git-merge`, as before.
- The unresolvable anomaly does not carry the `:merge/step` of the
  conflict it gave up on; an operator reads the step from the conflict
  paths.

### Layering

One stratum: the workflow component's multi-parent merge. Five commits,
in the order the task requires: the sequential merge fix; creator wiring
keeping a task's deps as they come; parent order; the test fixtures'
shape (split out for the commit budget); forwarding the strategy, with
this document.

## Testing Plan

- `merge-parent-branches-integration-test` (real git, mock resolution
  agent via `:dag/resolution-overrides` `:agent-edit-fn`):
  - `sequential-merge-resumes-after-a-resolved-conflict-test`: three
    parents; the first step conflicts and is resolved; the third parent
    adds `src/c.txt`. The base contains `src/c.txt` and the resolution.
    On main the base lacks `src/c.txt`.
  - `sequential-merge-resolves-each-conflicting-step-test`: every step
    conflicts; both are resolved in turn, iterations sum to 2, and the
    base holds the second resolution.
  - `sequential-merge-fails-on-a-later-unresolvable-conflict-test`: step
    1's conflict is resolved, step 2's is not. The unresolvable anomaly is
    returned and no namespaced base ref is written. On main the merge
    succeeds with the ref at step 1's resolution.
- `dag-orchestrator-test`:
  - `plan-to-dag-tasks-keeps-declared-dep-order-test`: a vector keeps
    declaration order (not `str` order); a repeat keeps its first
    position.
  - `plan-to-dag-tasks-sorts-set-deps-by-str-test`: a set is sorted by
    `str`; mixed-case UUID strings sort by their normalized UUIDs.
  - `plan-to-dag-tasks-forwards-merge-strategy-test`: the key reaches
    the DAG task. On main it is nil and the set tests see hash order.
  - `plan-to-dag-tasks-adds-creator-deps-test` (from main) asserts the
    vector shape.
- `dag-plan-component-deps-test`:
  `test-add-creator-deps-appends-to-ordered-deps`: a task with deps
  `[:zeta :alpha]` that names a new brick gets `[:zeta :alpha :widget]`.
  On main its deps come back as a set.
- The workflow DAG suites (orchestrator, resilience execution, finalize,
  task execution, monitor, merge cancel, merge resolution, resolution
  agent, plan bricks, creator wiring, configurable stop), the
  project-level orchestrator integration test, and the
  dag-executor branch-registry test pass.
- `bb pre-commit` (commit budget, `poly check`, clj-kondo, stratum-lint,
  markdown, precommit and GraalVM tests) passes on each commit.

## Deployment Plan

No deployment step. Takes effect on the next run.

## Related Issues/PRs

- Base branch: main at 21deea8. Depends on: none.
- Supersedes miniforge-ai/miniforge#2648 (closed unmerged).

## Checklist

- [x] Real-git regression for the dropped parents
- [x] Parent order decided and tested for vectors and sets
- [x] `:task/merge-strategy` forwarded only after the merge fix
- [x] Adversarial review and pinned-standards check
