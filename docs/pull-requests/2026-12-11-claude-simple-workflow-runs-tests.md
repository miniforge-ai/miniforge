<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): the simple workflow passes only when its tests pass

## Overview

The `:simple` workflow was plan, implement, done. A run passed when
implement's gates passed, and those gates check the diff (syntax, format,
lint, secrets, stale references). Nothing ran the code. This PR adds a
verify phase between implement and done, so a run passes only when its
tests pass. A failed verify returns to implement with the failures in its
prompt.

## Motivation

`:simple` dogfood runs passed with code that did not work:

1. Run 12 (rn-13-success-predicates): passed, and the output did not load.
2. Runs 27 and 34: passed, and the output did not load. Runs 29 and 37:
   passed with failing tests in the output.
3. Run 63 (rn-16-index-quality): passed, and the output broke the repo's
   classpath. `deps.edn` gained `:local/root` entries for two new
   components that have no `deps.edn`, so `clojure -M:dev:test` fails at
   start.

The operator's rule: a pass means the code works, so tests are required
for a pass unless a policy says otherwise.

## Changes in Detail

1. `components/workflow/resources/workflows/simple.edn` and
   `simple-v2.0.0.edn` (the loader reads the versioned file when a run
   names version 2.0.0, the other one otherwise): the pipeline is now
   plan, implement, verify, done. Verify uses its registry defaults, the
   `:lint`, `:tests-pass` and `:policy-verify` gates, and `:on-fail
   :implement`. The description names the new phase, and a stale comment
   that listed implement's gates as `[:syntax :lint]` now defers to the
   registry.
2. New `components/workflow/test/ai/miniforge/workflow/simple_workflow_definition_test.clj`:
   both files run verify after implement and before done, verify returns
   to implement on failure, verify keeps the registry's gate list, and a
   DAG task under `:simple` runs implement, verify, done.

## Behaviour changes

1. Each `:simple` task now runs the test command (`bb test` in this repo,
   the full suite) before it passes. Dogfood verify phases have taken 17
   to 40 minutes here, including waits for a test slot.
2. Each `:simple` task now meets the policy judge (`:policy-verify`).
   Leaving it out is not an option: the phase registry puts policy gates
   back into any gate list that drops them (`merge-with-defaults`). This
   matches the rule that policies decide what a pass needs.
3. A DAG task's sub-workflow is its parent's pipeline minus explore, plan
   and observe, so every DAG task under `:simple` gets the verify phase.

## Testing Plan

1. New `ai.miniforge.workflow.simple-workflow-definition-test`: 2 tests,
   7 assertions, pass. With main's `simple.edn` restored it fails 3
   assertions.
2. `loader-test`, `registry-test`, `dag-task-execution-test`,
   `simple-workflow-execution-test`, `configurable-test` and the new test:
   32 tests, 158 assertions, 0 failures.
3. clj-kondo and stratum-lint clean on the new test file.

## Deployment Plan

None. The next `:simple` run picks up the new pipeline.

## Related Issues/PRs

1. Findings 54 and 108 from the Linux dogfood loop: `:simple` passed code
   that did not load or test.
2. Verify's default gates are pinned by
   `components/phase-software-factory/test/ai/miniforge/phase_software_factory/verify_test.clj`.

## Checklist

- [x] Both copies of the `:simple` workflow changed the same way
- [x] Test fails on main's workflow and passes on this one
- [x] Behaviour changes listed above
