<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): a DAG task depends on the task that creates a brick it names

## Overview

A DAG task's worktree is built from its dependencies' branches only.
When a plan gives a task no path to the task that creates a new brick
the first task uses, that brick is missing from the first task's
worktree. The implementer then drops the dependency or builds a
stand-in, and the work no longer matches the plan.

`plan->dag-tasks` now adds that edge. A task writes a new brick when it
lists the brick's `deps.edn` among its exclusive files and the brick is
absent from the run's spec branch, which every root task forks from. The
brick's creators are its first writers: those that reach no other writer
of it. Another task names the brick when its description or one of its
exclusive files contains the brick's name as a whole name. Each such
task that does not write the brick gets the creators as dependencies,
unless it already reaches one or the edge would close a cycle.

## Motivation

In the Linux dogfood loop, run 26 (rn-16-index-quality) planned four
tasks. Task 2 creates `components/canary`, and its description says its
`deps.edn` depends on `index-quality` and that it uses
`index-quality.interface`. Task 1 creates `components/index-quality`.
The plan gave task 2 no dependency on task 1, so both ran in parallel
from main. Task 2's `canary/deps.edn` left `index-quality` out. Task 4,
an integration test calling `index-quality/measure-quality`, depends
only on task 3, which depends only on task 2, so it would not see
`index-quality` either. The plan summary claimed task 1's work reached
task 3 transitively; no edge supported that.

The planner prompt already asks for every dependency (PR #2647). This
check does not rely on the planner getting it right.

## Changes in Detail

1. `workflow/dag-plan-bricks` (new) reads bricks from plan tasks:
   - `brick-deps-dir`: the brick directory when a path is a brick's
     `deps.edn` under `components/` or `bases/`.
   - `created-bricks`: those a task lists that do not exist yet.
   - `brick-name-pattern`: matches a brick name, or its underscore form,
     not preceded or followed by a word character or a hyphen.
     `index-quality` matches in `index-quality.interface` and
     `index_quality/core.clj`, but not in `repo-index-quality-measured`.
   - `names-brick?`: the pattern against the task's description and
     exclusive files.
2. `workflow/dag-plan-component-deps` (new):
   - `brick-writers`: each new brick's writers.
   - `first-writers`: the writers that reach no other writer, so a task
     that edits the brick's `deps.edn` after its creation is not taken
     for the creator.
   - `add-creator-deps` adds the creator edges in stratum order, so a
     later task that reaches the creator through an earlier one gets no
     direct edge. It skips an edge whose creator already reaches the
     task, and returns the added and skipped edges.
3. `dag-plan/plan->dag-tasks` calls `add-creator-deps` after stratum
   wiring. `brick-exists-at` checks each brick with `git cat-file -e` at
   the spec branch (`default-spec-branch`) in
   `dag-merge-git/host-repo-path`, so a brick that only the host's
   checked-out branch has still counts as new. A path git cannot resolve
   counts as absent. It logs `:dag/creator-deps-added` at info and
   `:dag/creator-deps-cycle-skipped` at warn.

### Scope

Only bricks that the plan creates count. A task that uses new functions
another task adds to an existing brick still needs the planner to list
that edge. The check reads names, so a new brick whose name is a common
word could gain an edge from prose. When the spec branch does not
resolve in the host repository, every listed brick counts as new. The
check never removes an edge. An extra edge runs the two tasks in
sequence, skips the dependent when the creator fails
(`scheduler/skip-dependent-tasks`), and, when the dependent already had
a parent, makes its worktree merge both parents' branches.

## Testing Plan

1. New `dag-plan-bricks-test` (brick detection, name matching) and
   `dag-plan-component-deps-test` (reachability; the run-26 plan shape,
   where task 2 gains task 1 and nothing else changes; existing bricks,
   no change; two new bricks naming each other, one edge added and the
   reverse skipped; a later task that edits a new brick's `deps.edn`,
   where the user still gains the first writer). `dag-orchestrator-test`
   adds `plan->dag-tasks` against a temporary git repository whose spec
   branch holds one brick and whose checked-out branch holds both.
2. The DAG-related workflow test namespaces pass on the JVM (111 tests,
   408 assertions).
3. Replay of the 28 planner-written plans in this loop's stream dumps:
   only run 26's plan gains an edge (canary on index-quality). The three
   other plans that create bricks (`credential-store`, `otel-export`,
   `contract-manifest`) gain none. No archived plan lists one brick's
   `deps.edn` in two tasks.
4. clj-kondo reports nothing; `stratum-lint --fix` leaves every changed
   file unchanged.

## Deployment Plan

No migration. Plans whose tasks create and use a new brick without an
edge now run those tasks in sequence instead of in parallel.

## Related Issues/PRs

Found by the Linux dogfood loop (run 26, rn-16-index-quality). Related
to PR #2647, which removed the single-parent rule from the planner
prompt.

## Checklist

- [x] Regression test fails on the previous code (the run-26 plan shape
      gains no edge without this change)
- [x] Adversarial review and pinned-standards check
