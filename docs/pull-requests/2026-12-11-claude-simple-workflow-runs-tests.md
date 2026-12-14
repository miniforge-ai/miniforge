<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): a run passes only when its tests pass, already-done claims included

## Overview

The `:simple` workflow was plan, implement, done. A run passed when
implement's gates passed, and those gates check the diff (syntax, format,
lint, secrets, stale references). Nothing ran the code. This PR adds a
verify phase between implement and done, so a run passes only when its
tests pass. A failed verify returns to implement with the failures in its
prompt.

A phase can also report its work already done: the planner returns
`:already-satisfied`, the implementer `:already-implemented`. In every
workflow the engine sent that result straight to the `:done` phase, so
the claim skipped verify and review. This PR treats it as a success: the
run goes on to the next phase, verify runs the tests, and review checks
the claim against the task.

## Motivation

`:simple` dogfood runs passed with code that did not work:

1. Run 12 (rn-13-success-predicates): passed, and the output did not load.
2. Runs 27 and 34: passed, and the output did not load. Runs 29 and 37:
   passed with failing tests in the output.
3. Run 63 (rn-16-index-quality): passed, and the output broke the repo's
   classpath. `deps.edn` gained `:local/root` entries for two new
   components that have no `deps.edn`, so `clojure -M:dev:test` fails at
   start.

Already-done claims skipped every check:

1. Run 67 (n06-compliance-metadata, canonical SDLC): the planner reported
   the spec already satisfied after 2.2 minutes, and the run passed. One
   acceptance criterion was not met: nothing outside the tests calls
   `append-access-log-entry`.
2. Run 36 (rn-04-sli-slo-engine): the planner reported the spec already
   satisfied, and the run passed with no test run and no review.

The operator's rules: a pass means the code works, so tests are required
for a pass unless a policy says otherwise; and every claim a phase makes
is evaluated and verified, since an "already done" result may not have
covered the tests or telemetry the task needs.

## Changes in Detail

1. `components/workflow/resources/workflows/simple.edn` and
   `simple-v2.0.0.edn` (the loader reads the versioned file when a run
   names version 2.0.0, the other one otherwise): the pipeline is now
   plan, implement, verify, done. Verify uses its registry defaults, the
   `:lint`, `:tests-pass` and `:policy-verify` gates, and `:on-fail
   :implement`. The description names the new phase, and a stale comment
   that listed implement's gates as `[:syntax :lint]` now defers to the
   registry.
2. `components/workflow/src/ai/miniforge/workflow/execution_transition.clj`
   `determine-phase-event`: an already-done result now produces
   `:phase/succeed`, through `phase/succeeded-or-done?`, in place of
   `:phase/already-done`.
3. `components/workflow/src/ai/miniforge/workflow/state_transitions.clj`
   `phase-state`: the `:phase/already-done` transition and
   `already-done-target`, which sent it to the `:done` phase, are removed.
   Nothing else sent that event.
4. `components/agent/src/ai/miniforge/agent/reviewer/prompts.clj`
   `format-artifact-for-review`: a code artifact with an empty
   `:code/files`, which is what an `:already-implemented` result carries,
   no longer renders as an empty code section. The reviewer sees "No files
   changed", implement's summary, and an instruction to find, for each
   requirement, the code that meets it and the test that covers it, and
   to request changes for a requirement with neither. The text is
   neutral about why no files changed, because review's worktree fallback
   can also return an empty file list. `format-artifact-manifest` falls
   back to the same text for an empty list. The two messages are in
   `components/agent/resources/config/agent/messages/en-US.edn`.
5. New `components/workflow/test/ai/miniforge/workflow/simple_workflow_definition_test.clj`:
   both files run verify after implement and before done, verify returns
   to implement on failure, verify keeps the registry's gate list, a DAG
   task under `:simple` runs implement, verify, done, and in both files a
   plan reporting the work done moves the machine to implement and an
   implement reporting it done moves it to verify.
6. Updated tests: `fsm_test.clj`, `phase_transitions_test.clj` and
   `state_topology_test.clj` asserted the removed transition;
   `reviewer/prompts_test.clj` covers the empty-file-list text.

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
4. In every workflow, an already-done result goes on to the next phase.
   A plan reported `:already-satisfied` carries no tasks, so the DAG is
   skipped (`dag-skip-reason` `:no-tasks`) and implement runs on the whole
   spec, with the plan's summary and evidence in its task (`:task/plan`);
   the implementer can confirm the claim or add the missing tests or
   telemetry. An implement
   reported `:already-implemented` goes to verify and then review. In the
   canonical SDLC, release still skips an `:already-implemented` task
   that changed nothing (`release.clj`), and observe and done follow.
5. A run that used to end in about two minutes on an already-done claim
   now pays for an implementer turn, the test suite and a review.
6. When verify fails after an `:already-implemented` claim, implement's
   existing check fails the next bare `:already-implemented` reply that
   comes without a repair (`unverified-already-implemented?`).
7. `apply-gate-validation` still skips the claiming phase's own gates. Its
   output has no change for them to check; verify's and review's gates
   run on their own results.

## Testing Plan

1. New `ai.miniforge.workflow.simple-workflow-definition-test`: 3 tests,
   11 assertions, pass. With main's `simple.edn` and `simple-v2.0.0.edn`
   restored it fails 7 assertions; with main's `execution_transition.clj`
   and `state_transitions.clj` restored it fails 4.
2. `ai.miniforge.agent.reviewer.prompts-test`: with main's `prompts.clj`
   restored, the new assertions fail 5 times.
3. Every workflow test namespace (192), plus
   `ai.miniforge.cli.catalog.execution-test` and
   `ai.miniforge.phase-software-factory.plan-dag-activation-test`, which
   use already-done statuses: 1200 tests, 4592 assertions, 0 failures.
4. The whole agent component (65 namespaces): 667 tests, 3303
   assertions, 0 failures.
5. clj-kondo and stratum-lint clean on every changed Clojure file.

## Deployment Plan

None. The next `:simple` run picks up the new pipeline.

## Related Issues/PRs

1. Findings 54 and 108 from the Linux dogfood loop: `:simple` passed code
   that did not load or test.
2. Verify's default gates are pinned by
   `components/phase-software-factory/test/ai/miniforge/phase_software_factory/verify_test.clj`.

## Checklist

- [x] Both copies of the `:simple` workflow changed the same way
- [x] Tests fail on main's workflow, engine and reviewer prompt, and pass on this branch
- [x] Behaviour changes listed above
