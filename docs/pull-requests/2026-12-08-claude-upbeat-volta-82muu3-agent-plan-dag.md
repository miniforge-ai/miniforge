<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): an agent plan phase's parallelizable plan runs as a DAG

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

## Layer

Domain (workflow component internals). Base branch: `main`.

## Depends on

- #2692 (split `configurable` into three-layer namespaces), merged.
  Before it, a commit staging `configurable.clj`, where this function
  lived, failed stratum-lint SL003.

## Motivation

Copilot found this on #2692. The function moved unchanged in that
behavior-neutral split, so the fix comes here, in its own PR.

## Changes in Detail

- `configurable-dag/extract-plan-from-result`: for each artifact, a map
  with `:plan/id` is returned as is; a map with `:artifact/type :plan`
  gives its `:artifact/content`. A `:plan` artifact with no content now
  gives nil, so the search moves on to the next artifact instead of
  stopping at an artifact with no plan in it. The function stays at
  Layer 0.

Behavior change: a configurable workflow whose agent `:plan` phase
returns a parallelizable plan now runs that plan's tasks through the DAG
orchestrator, as a handler's plan already did. The
`:disable-dag-parallelization` execution option turns this off. The
configurable runner is reached through
`workflow.interface/execute-workflow`.

## Testing Plan

- `configurable-dag-test/test-agent-plan-artifact-runs-as-dag` (new):
  builds the phase result with `configurable-result/build-successful-phase-result`
  from a loop result carrying a two-task plan, as an agent `:plan` phase
  produces it, and checks `should-parallelize-plan?` returns that plan.
  With the source change reverted, it fails.
- `test-plan-runs-as-dag-only-when-parallelization-is-on` still covers a
  handler's raw plan.
- On main after #2696, the five `configurable*` test namespaces and the
  project tests `configurable-integration-test` and `financial-etl-test`
  pass on the JVM: 24 tests, 110 assertions.

## Deployment Plan

No deployment. See the behavior change above.

## Related Issues/PRs

- #2692: Copilot's finding on `extract-plan-from-result`.

## Checklist

- [x] Agent plan artifacts give their plan; raw handler plans unchanged
- [x] Regression test builds the result through `build-successful-phase-result`
- [x] Fails with the source change reverted
- [x] `bb pre-commit` passes
- [ ] CI green
- [ ] Copilot review addressed
