<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(dag-executor): drop the v1 single-parent anomaly from the branch registry

## Overview

Multi-parent DAG tasks already run on main: the orchestrator merges a
fan-in task's parent branches with `merge-parent-branches!`. The
dag-executor's branch registry still carried the v1 rule that rejected
such plans. It built a `:anomalies/dag-non-forest` anomaly, and its
messages and docstrings said multi-parent plans were not supported.
This PR removes that anomaly and rewrites the text so the registry
matches `specs/informative/I-DAG-MULTI-PARENT-MERGE.md` §7.1 and the
paragraph after §7.2.

## Layer

Domain: the dag-executor branch registry and its interface. The PR
also updates the two workflow (Application) namespaces that call the
changed interface functions. Without them main would not compile, so
they cannot land in a separate PR.

## Depends On

None. Base branch: `main`.

## Motivation

§7.1 asks for three changes to the branch registry:

- drop the v1 forest-only anomaly;
- replace the multi-parent anomaly path of `resolve-base-branch`;
- keep `validate-forest` / `forest?` only as informational plan-quality
  helpers.

The planner prompt now allows several dependencies
(miniforge-ai/miniforge#2647). Before this PR, the dag-executor still
described every fan-in plan as one it rejects.

## Decisions

The brief assumed `validate-dag-forest` and `resolve-base-branch` had no
callers outside the dag-executor. `git grep` on main showed callers for
both:

- `dag-plan/log-multi-parent-detected!` called `validate-dag-forest`.
  It read the fan-in task list out of the anomaly's `:anomaly/data`.
- `dag-sub-workflow/resolve-task-base-branch` called
  `resolve-base-branch`. `task-sub-opts` calls it only for tasks with
  zero or one dependency. It sends a multi-parent task to
  `merge-parents` first.

`dag-forest?` and `resolve-base-branch-error?` had no callers outside
dag-executor tests. The operator chose these two options:

1. **Forest helpers become data.** `fan-in-tasks` replaces
   `validate-forest`. It returns
   `[{:task/id :dep-count :dependencies}]` for each multi-parent task,
   in plan order, or `[]` for a forest. It returns no anomaly. The
   interface exports it as `dag-fan-in-tasks`.
   `no-dead-code` (dewey 008) applies to `forest?` / `dag-forest?` and
   `resolve-error?` / `resolve-base-branch-error?`, so this PR deletes
   them.
   The smaller diff would have kept `validate-forest` and reworded its
   docstring. It would still return an anomaly, an error value, for a
   plan that is valid, and every caller would have to unwrap it.
   Returning the list itself is the simpler design.
2. **`resolve-base-branch` guards against multi-parent input.** Given
   two or more dependencies, it throws `IllegalArgumentException`. The
   dewey 005 rule lets code throw for a programmer error that correct
   callers cannot reach. A caller that skips the `multi-parent?` check
   fails loudly. It does not silently fork the task off the spec branch,
   which is how the 2026-04-30 dogfood bug happened. The function now
   returns only strings.
   `dag_merge_attempt.clj` already calls `resolve-multi-parent-base`,
   so the spec's "return the normalized multi-parent result" option
   would duplicate that work.

## Changes in Detail

### dag-executor

- `branch_registry.clj`
  - Removes `dag-non-forest-anomaly`, `dag-non-forest-anomaly-type`,
    `non-forest-anomaly`, `resolve-error?`, `multi-parent-tasks`,
    `validate-forest`, `forest?`, the `t` translator, and the
    `anomaly` and `messages` requires.
  - In `resolve-base-branch`, the 2+ dependency case now throws
    `multi-parent-base-error` (`IllegalArgumentException`). The zero-
    and one-dependency cases are unchanged.
  - Adds `fan-in-tasks` and the private `fan-in-entry`, which uses
    `multi-parent?`.
  - Rewrites the namespace docstring. It no longer lists layers or
    describes the "Stage 1A / 1B" gate. The `(comment …)` examples
    show the new behavior.
  - Strata: `stratum-lint --fix` regrouped definitions by the real
    call graph and tagged each with `^{:stratum n}`. Three functions
    that call nothing else in the file, `multi-parent?`,
    `collapse-duplicate-tips` and `hex-digest`, moved from Layer 3 into
    Layer 0. `resolve-multi-parent-base` and `compute-input-key` moved
    from Layer 3 into Layer 1. Their code is unchanged. On main this
    file failed SL003 (four layers) and SL004 (`t` above the first
    heading). It now uses Layers 0–2 and lints clean.
- `interface.clj`
  - Removes `resolve-base-branch-error?`, `validate-dag-forest` and
    `dag-forest?`.
  - Adds `dag-fan-in-tasks`.
  - Updates the `resolve-base-branch` docstring.
- `resources/config/dag-executor/branch_registry/messages/en-US.edn`:
  deleted. Both keys (`:resolve/multi-parent`, `:validate/multi-parent`)
  served only the removed anomaly. The guard's text is a
  programmer-error message, which `localization` (dewey 050) exempts
  from the catalog. `compute-input-key` follows the same pattern.

### workflow (callers of the changed interface)

- `dag_plan.clj`
  - `log-multi-parent-detected!` now reads `dag/dag-fan-in-tasks`
    directly and logs it only when the list is non-empty. The log
    payload `{:plan-id … :multi-parent-tasks […]}` is unchanged.
  - The `task-defs->forest-shape` docstring now names
    `dag-fan-in-tasks` and no longer describes v1/v2 history.
  - The `traverse-levels` docstring no longer points to the deleted
    `:anomalies/dag-non-forest` convention.
- `dag_sub_workflow.clj`: `resolve-base-branch` now returns only
  strings. `task-sub-opts` therefore loses the old branch that passed
  a map through, and the part of its comment that explained it. The
  `resolve-task-base-branch` docstring now says it returns a branch
  string.

### Tests

- `branch_registry/dag_non_forest_anomaly_shape_test.clj`: deleted.
  It tested only the shape of the removed anomaly and
  `resolve-error?`.
- `branch_registry_test.clj`
  - `resolve-multiple-deps-throws-test` checks that two dependencies,
    registered or not, throw `IllegalArgumentException`, and that the
    message names `merge-parent-branches!`.
  - `fan-in-tasks-*` tests replace the `validate-forest` / `forest?`
    tests. They cover four forest cases: empty, roots only, a chain,
    and fan-out. Each returns `[]`. A diamond returns one plain entry.
    A plan with several fan-in tasks returns all of them, in plan
    order.
  - A `plan-task` factory builds the test plans.
  - `stratum-lint --fix` added `^{:stratum n}` tags to the test
    definitions. The original file failed SL003 (four layers).
- `dag_orchestrator_test.clj`: `execute-plan-as-dag-accepts-forest-test`
  also checks that a plan with no fan-in task logs no
  `:dag/multi-parent-detected` event.

### Commit stack

The change is split into five commits so each stays under the
200-line commit budget without an override. The PR squash-merges, so
the split serves review only:

1. Tag the branch-registry tests with their stratum (`--fix` only).
2. Regroup `branch_registry.clj` by call depth (`--fix` only). No
   definition or comment changes.
3. `resolve-base-branch` throws on multi-parent input. This commit
   removes the resolve anomaly and its predicate, updates
   `dag-sub-workflow`, and deletes the shape test.
4. Add `fan-in-tasks` / `dag-fan-in-tasks` and switch
   `log-multi-parent-detected!` to it.
5. Remove `validate-forest`, `forest?`, the anomaly constants, the
   translator, the message catalog and their tests, and rewrite the
   namespace docstring.

`bb pr-budget` measures the net diff from main at 559 of 600
reportable lines.

## Breaking Changes

The dag-executor interface changes:

- Removed: `resolve-base-branch-error?`, `validate-dag-forest`,
  `dag-forest?`.
- Added: `dag-fan-in-tasks`.
- Changed: `resolve-base-branch` throws on 2+ dependencies. Before, it
  returned an anomaly.

The two workflow namespaces above were the only callers outside
dag-executor, and this PR updates both. `git grep` finds no other
callers.

## Out of Scope

- §7.1's normalized result uses `:sha` and carries `:merge/strategy`
  and `:merge/input-key`. `resolve-multi-parent-base` returns
  `:commit-sha` and only `:merge/parents`. `merge-parent-branches!`
  supplies the strategy and the input key. The spec and the code
  already differed before this PR, and this PR does not change that.
- `docs/runbooks/anomaly-convergence.md` still lists
  `:anomalies/dag-non-forest → :conflict`. That table maps the W0–W5
  migration's legacy categories. It does not list the anomalies that
  exist today.
- `components/agent/test/.../prompts_test.clj` still matches
  `dag-non-forest`. That pattern checks that the planner prompt never
  contains the old rule, so it remains correct.

## Testing Plan

1. JVM tests in `branch-registry-test`, `interface-test` (dag-executor),
   `dag-orchestrator-test` and `merge-parent-branches-integration-test`
   (workflow), and `prompts-test` (agent): 108 tests, 357 assertions,
   0 failures. `dag-orchestrator-test` checks that a diamond plan runs
   and that the `:dag/multi-parent-detected` log names task D.
2. The workflow tests over `dag-sub-workflow` and `task-sub-opts`
   (`dag-task-execution-test`, `dag-resilience-execution-test`,
   `runner-dag-context-test` and the two `*-unavailable-metrics-test`
   namespaces): 28 tests, 94 assertions, 0 failures.
3. clj-kondo reports 0 errors and 0 warnings on the changed files.
4. `stratum-lint` reports no findings on the changed files, and a
   second `--fix` makes no further changes.
5. `bb pre-commit` passed before each of the five commits. It runs
   the commit budget, `poly check`, clj-kondo, stratum-lint, the
   Markdown formatter, the pre-commit smoke set (388 tests) and the
   GraalVM check. It was run by hand: the repo hook is not installed
   in this clone. `bb bootstrap` installs the hook only for
   `@miniforge.ai` committers, because the hook's email check rejects
   other authors.

## Deployment Plan

There is no migration. Plans run exactly as before: the multi-parent
log carries the same payload, and single-parent base resolution is
unchanged.

## Related Issues/PRs

- `specs/informative/I-DAG-MULTI-PARENT-MERGE.md` §7.1, §7.2
- miniforge-ai/miniforge#2647 (planner prompt allows several
  dependencies)

## Checklist

- [x] No dag-executor code, message or docstring describes the v1
      single-parent restriction
- [x] Tests check the new behavior (guard and `fan-in-tasks`)
- [x] Callers outside dag-executor updated in the same PR
- [x] Adversarial review and pinned-standards check
