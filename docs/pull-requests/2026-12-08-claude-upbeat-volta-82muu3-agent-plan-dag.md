<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): a configurable plan runs as a DAG only when the DAG can run it

## Overview

A configurable workflow hands a successful `:plan` phase's plan to the
DAG orchestrator when the plan is parallelizable. For a plan from an
agent, that never happened. `build-successful-phase-result` wraps the
agent's plan in a standard artifact, with the plan under
`:artifact/content`. `extract-plan-from-result` returned that outer
artifact, which has no `:plan/tasks`, so `parallelizable-plan?` was
false and the plan ran sequentially even when its tasks were
independent. Plans from a phase handler, which return the raw plan, were
not affected.

`extract-plan-from-result` now returns a handler's raw plan as is, or
the plan an agent's `:plan` artifact holds as its content.

With that fixed, a second gap shows. Given an `:llm-backend`, each DAG
task runs a sub-workflow through `:execution/run-pipeline-fn`. The
runner and the CLI plan executor set it; the configurable runner does
not. A configurable run with an `:llm-backend` and no
`:execution/run-pipeline-fn` failed every task
with a `NullPointerException`. A plan now goes to the DAG only when the
DAG can run its tasks; otherwise the plan phase continues sequentially.

## Layer

Domain (workflow component internals). Base branch: `main`.

## Depends on

- #2692 (split `configurable` into three-layer namespaces), merged.
  Before it, a commit staging `configurable.clj`, where this function
  lived, failed stratum-lint SL003.

## Motivation

Copilot found the unwrap gap on #2692. The function moved unchanged in
that behavior-neutral split, so the fix comes here, in its own PR.

Copilot found the second gap on this PR. Reproduced before the guard: a
configurable run whose handler plan has two independent tasks, given a
mock `:llm-backend`, recorded `:dag-execution-failed`, both tasks reporting
`Cannot invoke "clojure.lang.IFn.invoke(Object, Object, Object)"
because "run_pipeline" is null`. It was already there for handler
plans; the unwrap fix extends it to agent plans. The operator chose to
guard the hand-off here rather than build a pipeline for the
configurable path.

## Changes in Detail

- `configurable-dag/extract-plan-from-result`: for each artifact, a map
  with `:plan/id` is returned as is; a map with `:artifact/type :plan`
  gives its `:artifact/content`. A `:plan` artifact with no content now
  gives nil, so the search moves on to the next artifact instead of
  stopping at an artifact with no plan in it. The function stays at
  Layer 0.
- `dag-task-execution/runs-sub-workflow?` (new, Layer 0): true when a
  task's context has an `:llm-backend`. `execute-single-task` branches
  on it instead of reading the key itself, so the guard and the task
  runner share one rule.
- `configurable-dag/dag-can-run-tasks?` (new, private, Layer 0): true
  when tasks get placeholder results, or when the context carries an
  `:execution/run-pipeline-fn`.
- `configurable-dag/should-parallelize-plan?` also requires
  `dag-can-run-tasks?`; its docstring says why. It stays at Layer 1.
  `build-dag-context` passes the caller's context through, so a caller
  that supplies `:execution/run-pipeline-fn` gets it to each task.

Behavior changes, both through `workflow.interface/execute-workflow`,
the configurable runner's entry point:

- An agent `:plan` phase's parallelizable plan now runs through the DAG
  orchestrator, as a handler's plan already did, when the DAG can run
  its tasks. `:disable-dag-parallelization` turns this off. An agent
  phase builds its agent from the context's `:llm-backend`, so in
  practice an agent plan reaches the DAG only when the caller also
  passes `:execution/run-pipeline-fn`.
- A run with an `:llm-backend` and no `:execution/run-pipeline-fn` no
  longer sends a plan to the DAG. The plan phase continues
  sequentially instead of failing each task. A caller that wants
  parallel tasks passes `:execution/run-pipeline-fn`.

## Testing Plan

- `configurable-dag-test/test-agent-plan-artifact-runs-as-dag` (new):
  builds the phase result with `configurable-result/build-successful-phase-result`
  from a loop result carrying a two-task plan, as an agent `:plan` phase
  produces it, and checks `should-parallelize-plan?` returns that plan.
  With the source change reverted, it fails.
- `test-plan-runs-as-dag-only-when-parallelization-is-on` still covers a
  handler's raw plan, and two new cases cover the guard: an
  `:llm-backend` without `:execution/run-pipeline-fn` gives nil, and
  with one gives the plan.
- `configurable-dag-test/test-dag-tasks-run-through-the-callers-pipeline`
  (new): with an `:llm-backend` and an `:execution/run-pipeline-fn`,
  `execute-dag-for-plan` runs each task's sub-workflow through that
  function.
- `configurable-dag-stop-test/plan-the-dag-cannot-run-stays-off-the-dag-test`
  (new): a full run with an `:llm-backend` and no
  `:execution/run-pipeline-fn` succeeds, with no DAG result and no
  errors.
- Mutations, each reverted after: removing the guard fails four
  assertions; dropping `:execution/run-pipeline-fn` in
  `build-dag-context` fails the pipeline test.
- On the JVM, in one run: the five `configurable*` test namespaces,
  `interface-test`, the project tests `configurable-integration-test`
  and `financial-etl-test`, and the suites that reach
  `execute-single-task` (`dag-task-execution-test`,
  `dag-orchestrator-test`, `dag-operator-control-test`,
  `dag-finalize-test`, `dag-resilience-execution-test`,
  `dag-resilience-failover-test`, `runner-dag-context-test`) pass: 111
  tests, 394 assertions.

## Deployment Plan

No deployment. See the behavior change above.

## Related Issues/PRs

- #2692: Copilot's finding on `extract-plan-from-result`.
- #2698: Copilot's finding on `:execution/run-pipeline-fn`.

## Checklist

- [x] Agent plan artifacts give their plan; raw handler plans unchanged
- [x] Regression test builds the result through `build-successful-phase-result`
- [x] Fails with the source change reverted
- [x] A plan reaches the DAG only when the DAG can run its tasks
- [x] Guard and pipeline pass-through each fail under a mutation
- [x] `bb pre-commit` passes
- [ ] CI green
- [ ] Copilot review addressed
