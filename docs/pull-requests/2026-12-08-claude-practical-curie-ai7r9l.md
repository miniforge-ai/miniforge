<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(cli): a DAG file's tasks keep their exclusive files, component and stratum

## Overview

`mf run <file>` with a DAG-format file (`{:dag-id ... :tasks [...]}`) converts
each task with `plan-executor/normalize-dag-task`. That function built a new
map of five keys (`:task/id`, `:task/dependencies`, `:task/description`,
`:task/acceptance-criteria`, `:task/type`) and dropped every other key,
including `:task/exclusive-files`, `:task/component` and `:task/stratum`. It
now copies those three unchanged when the task declares them, so a DAG file's
tasks reach the DAG orchestrator with the same keys a plan file's tasks do.

## Motivation

The path, traced on main: `run.clj` detects `:dag-id` and calls
`plan-executor/execute-plan` → `normalize-dag-to-plan` → `normalize-dag-task`
→ `workflow/execute-plan-as-dag` → `dag-plan/plan->dag-tasks`.

`plan-task->dag-task` copies `:task/component`, `:task/exclusive-files` and
`:task/stratum` only when present, so for a DAG file all three were lost:

- `dag-loop/select-non-conflicting-batch` keeps tasks whose exclusive files
  overlap out of one parallel batch. With no files, DAG-file tasks that write
  the same file ran in parallel.
- `dag-sub-workflow/task-sub-input` puts the exclusive files under the
  sub-workflow input's `:files-in-scope`. With none, these tasks had no paths.
- `dag-plan/wire-stratum-deps` never saw a stratum.

## Changes in Detail

- `bases/cli/.../commands/plan_executor.clj`:
  - `plan-task-passthrough-keys`: `[:task/exclusive-files :task/component
    :task/stratum]`, the plan-task keys a DAG-file task spells the same way.
  - `normalize-dag-task` merges `(select-keys task plan-task-passthrough-keys)`
    into the map it built before. A task that declares none of the keys
    normalizes exactly as on main.
- `bases/cli/test/.../commands/plan_executor_test.clj` (new): the regression
  tests below.

### Decision: component and stratum pass through too

`plan->dag-tasks` reads all three keys, and the planner's `PlanTask` schema
declares all three. The normalizer converts a DAG task's shape to a plan
task's; it now keeps every plan-task key the DAG file spells the same way, and
the scheduling policy for each stays where it is (`wire-stratum-deps`,
`select-non-conflicting-batch`). The same task body now schedules the same way
in a DAG file and in a plan file.

Rejected: copy only `:task/exclusive-files` and drop `:task/stratum` because a
DAG file lists deps explicitly. That would keep silently ignoring a key the
file declares, which is the bug fixed here, and it would put a second,
format-specific rule for stratum in the normalizer.

Out of scope: only the namespaced plan-task keys are read. The bare `:files`
key in the archived `work/archive/stale/dogfood-tasks.edn` is not mapped.
Values pass through in the file's own shape, as a plan file's do; nothing is
coerced. A value in the wrong shape misbehaves as it would in a plan file: a
string `:task/stratum` now fails the run in `wire-stratum-deps` (`pos?` on a
string), where main ignored it.

### Behaviour change

DAG-file runs may now batch differently:

- **Overlapping exclusive files serialize.** Two ready tasks whose
  `:task/exclusive-files` share a path no longer run in the same parallel
  batch; `select-non-conflicting-batch` holds the later one back until a
  later batch. A run whose tasks write the same file can take longer; those
  tasks no longer write it concurrently.
- **Stratum wires deps.** A task with `:task/stratum` N > 0 and no deps (no
  `:task/deps`, or an empty set) now depends on every task at stratum N − 1.
  `wire-stratum-deps` counts a task without `:task/stratum` as stratum 0, so in
  a file that marks only some tasks, a stratum-1 task waits for every unmarked
  task. A task with explicit deps keeps them. Plan files already behave this
  way.
- **Component** is informational: the sub-workflow input carries
  `:task/component`, and `warn-potential-monolith` can now log
  `:plan/potential-monolith` for a one-task DAG file that spans more than one
  component or more than five files. A log line only.
- **Files in scope.** Each such task's sub-workflow input now carries
  `:files-in-scope`. `mf run`'s plan pipeline is implement → verify → done, so
  on main nothing in it reads that key: the implement phase reads
  `[:context :files-in-scope]` and `[:intent :scope]`, and the review phase
  does not run. The implementer's Task Paths section in the open
  miniforge-ai/miniforge#2651 reads `(:files-in-scope input)`, so these tasks
  feed it once that PR merges.

### Layering

One stratum: the CLI base's DAG-file adapter. No component changes.

`plan_executor.clj` already spans 4 layers on main (SL003; listed in the
2026-07-26 stratum-lint Wave 1 doc as namespace-split scope). The new
constant sits in Layer 0 and `normalize-dag-task` stays in Layer 1, so the
change adds no layer. The commit uses `MINIFORGE_STRATUM_BUDGET_MODE=warn`, as
earlier PRs on over-budget files did. Splitting the namespace would move the
normalizer out of `plan-executor` and is out of scope.

## Testing Plan

- `ai.miniforge.cli.main.commands.plan-executor-test` (new), through
  `normalize-dag-to-plan` on a DAG-file-shaped task (string id, `:task/deps`,
  bare `:description`):
  - exclusive files reach the plan task;
  - component and stratum reach the plan task;
  - a task without these keys gains none of them.

  On main the first two fail (3 assertions: each key is `nil`); the third
  passes on both.
- Trace through the real downstream code, not committed: a five-task DAG file
  run through `normalize-dag-to-plan` → `plan->dag-tasks` →
  `compute-ready-tasks` → `select-non-conflicting-batch` → `task-sub-input`.
  Tasks `a` and `b` share `x.clj`; the first batch held `a`, `c`, `e` and left
  `b` out. Their sub-inputs carried `:files-in-scope` `["x.clj"]` and
  `["x.clj" "y.clj"]`. A stratum-1 task with no deps depended on all four
  stratum-0 and unmarked tasks.
- `plan-executor-pipeline-test`, `run-exit-code-test`,
  `main-parse-errors-test` and `runner-control-wiring-test` pass.
- `bases/cli` is in `known-untested-bricks` (`scripts/test-since-stable.bb`):
  neither `bb test` nor `poly test :all` runs its tests, so CI does not run
  these. They were run with `clojure -M:dev:test`, against this branch and
  against main's `plan_executor.clj`.
- `bb pre-commit` (commit budget, `poly check`, clj-kondo, stratum-lint in
  warn mode, markdown, precommit smoke and GraalVM tests). The stratum
  autofix added `^{:stratum 0}` metadata to the new test file's Layer 0
  defs; nothing else.

## Deployment Plan

No deployment step. Takes effect on the next `mf run` of a DAG file.

## Related Issues/PRs

- Base: main at 9cd8ccf.
- miniforge-ai/miniforge#2651 (open): implementer Task Paths, which reads the
  `:files-in-scope` these tasks now carry.

## Checklist

- [x] Regression tests fail on main and pass here
- [x] Batching change stated (overlapping tasks serialize)
- [x] Adversarial review and pinned-standards check
