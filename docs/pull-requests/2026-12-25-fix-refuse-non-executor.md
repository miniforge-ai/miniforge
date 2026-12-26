<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): refuse a run handed an :executor that is not a TaskExecutor

## Overview

`run-pipeline` now refuses an `:executor` option that does not satisfy `TaskExecutor`. The refusal comes from
`runner-preparation/acquire-environment`, before any environment is acquired or a phase runs. It is an
`:anomalies/incorrect` anomaly with a catalog message (`:env/not-an-executor`) and the value's type as
`:executor/type`.

Tests that handed a run a keyword or a map as its executor now hand it a stub `TaskExecutor`. That ends the
`:workflow/persist-failed` warnings the pre-commit smoke run printed.

## Motivation

Three `runner_test` tests in the pre-commit smoke set passed `::stub-executor` as a pre-acquired executor, with
fixed `/tmp` paths. At each boundary persist, `dag/persist-workspace!` on the keyword threw
`IllegalArgumentException`. The boundary's catch logged `:workflow/persist-failed`, `track-unpersisted` marked the
phase, and the run completed. The smoke run printed those warnings on every commit.

`run-pipeline` took any value as its executor. A caller handing it something else got a run that completed with
none of its phases persisted, and a warning per boundary as the only sign. No production path does this today: the
CLI's sandbox prepares a real executor, a DAG task's child run gets none, and the job catalog strips `:executor`.
The check makes the run fail at its start instead.

## Changes in Detail

1. `runner_environment.clj`: new `refuse-non-executor!`. A non-nil executor that does not satisfy
   `dag/TaskExecutor` throws `:anomalies/incorrect` with `:env/not-an-executor`, naming the workflow and the
   value's type. The data carries `:workflow/id` and `:executor/type`.
2. `runner_preparation.clj`, `acquire-environment`: calls it first, before the governed-mode refusals. Its
   docstring says so.
3. `workflow/messages/en-US.edn`: `:env/not-an-executor`.
4. `environment_test_fixtures.clj`: new `task-executor`, a `TaskExecutor` of a given kind. Every protocol method
   returns a canned ok result and touches nothing. Its persist reports no changes.
5. `runner_test.clj`: the three tests use the stub, each with a temp directory of its own, and collect the boundary
   persist's log. Each asserts `:workflow/persist-no-changes`, which only the executor's own persist answer
   produces, and no `:workflow/persist-failed`. The directory is not a repository, so the persist's secrets scan
   finds it uninspectable at once and holds the push. The tests are about `run-pipeline`'s handling of the
   executor, not persistence, so they use no real repository and no stubbed scan. They are renamed:
   1. `run-pipeline-uses-pre-acquired-executor-test` → `test-a-pre-acquired-executor-lands-in-the-context-and-persists`.
   2. `run-pipeline-threads-acquired-default-branch-test` → `test-the-branch-a-worktree-is-acquired-from-is-kept`.
   3. `run-pipeline-threads-resume-workspace-to-acquisition-test` → `test-a-resume-workspace-reaches-environment-acquisition`.
6. Tests the refusal would break, because they handed `acquire-environment` or `run-pipeline` a keyword or a map,
   now use the stub. The `dag/executor-type` redefinitions that read a type out of a map or a keyword are gone,
   since the stub answers its own type. Each changed test now has a `test-…` name and "given … → …" testing
   strings:
   1. `runner_environment_governed_required_test`: `local-runs-are-refused-when-governed-is-required-test` →
      `test-local-runs-are-refused-when-governed-is-required`.
   2. `runner_environment_codex_network_test`: `governed-runs-with-codex-network-access-are-refused-test` →
      `test-governed-runs-with-codex-network-access-are-refused`.
   3. `runner_environment_skip_test`: `a-run-that-skips-its-environment-refuses-options-that-need-one-test` →
      `test-a-run-that-skips-its-environment-refuses-options-that-need-one`.
   4. `runner_pipeline_test`: `acquire-environment-skips-when-pre-acquired-test` →
      `test-a-pre-acquired-executor-is-not-acquired-again`.
   5. `environment_promotion_integration_test`: `full-pipeline-environment-flows-through-phases-test` →
      `test-a-pre-acquired-environment-flows-through-every-phase`,
      `environment-id-propagates-via-pre-acquired-shortcut-test` →
      `test-a-pre-acquired-environment-id-reaches-the-context`, and
      `pre-acquired-executor-not-released-by-runner-test` →
      `test-the-runner-leaves-a-pre-acquired-executor-to-its-caller`.
   6. `environment_notifications_test`: its `pre-acquired-notices` helper; its tests are unchanged.
   7. `governed_egress_warning_integration_test` (project): the `--sandbox` path's prepared executor is a stub
      `TaskExecutor` instead of `:capsule`.
7. `runner_preparation_test`: new `test-a-run-handed-a-non-executor-is-refused-before-it-runs`, for a keyword and a
   map. It catches the refusal with slingshot `try+`, selecting `:anomalies/incorrect`, and reads the anomaly's own
   keys. `runner_test`'s `with-persist-log` also uses `try+` (rule 211).

None of the changed tests uses a real repository. The promotion tests already ran in a plain temp directory. The
governed-egress project test keeps its git calls for the stubbed worktree, as before.

## Testing Plan

1. JVM, the whole `components/workflow` test suite (198 namespaces).
2. The CLI and project namespaces that run a pipeline: the `workflow-runner` and `main.commands` tests that call
   `run-pipeline`, `governed_egress_warning_integration_test`, `runner_integration_test`,
   `webhook_serve_smoke_test`, `resume_repo_worktree_integration_test` and
   `artifact_validation_integration_test`.
3. The pre-commit smoke set, counting `persist-failed` lines in its output.
4. Timing of the three runner tests against their originals at the base, and of the new refusal test.
5. Mutants:
   1. The `refuse-non-executor!` call removed from `acquire-environment`.
   2. The stub's persist throwing, as a keyword executor's did.
6. stratum-lint check, then `--fix` on a copy: no finding, and `--fix` changes nothing. clj-kondo: no error or
   warning.

### Results

1. The workflow suite: 1242 tests, 5229 assertions, 1 failure and 1 error, both in
   `runner_checkpoint_test/the-announced-path-is-absolute-for-a-relative-root`. This is a known local failure,
   unrelated to this PR: it fails the same way at the base, 2208cab5da. The test relativizes a temp directory
   against the working directory, which sits on another volume on this host, so it depends on the host. It touches
   no code this PR changes; a separate fix should make its temp directory under the working directory.
2. The CLI and project namespaces: 118 tests, 530 assertions, no failure.
3. The smoke set: 416 tests, 1710 assertions, no failure, and no `persist-failed` line.
4. Warm timings of the three runner tests, base → this branch: 535 → 641 ms (pre-acquired executor), 546 → 638 ms
   (branch), 887 → 566 ms (resume workspace). The other `run-pipeline` tests in `runner_test` take 430 to 550 ms.
   The new refusal test, which calls `acquire-environment` directly, takes 0.5 ms.
5. Mutants, each fails tests:
   1. No refusal: 6 failures, all in the new refusal test, out of 8 tests in `runner_preparation_test`.
   2. The stub's persist throwing: 3 failures, one in each of the three runner tests.
6. stratum-lint and clj-kondo: as in Testing Plan item 6.
7. After Copilot's review of b5d5acdeee (the two tests caught with a plain `try`):
   1. `runner_preparation_test` and `runner_test`: 42 tests, 128 assertions, no failure. The refusal test takes
      0.5 ms, warm.
   2. Mutants, run against `runner_preparation_test` (8 tests): no refusal, 6 failures; the refusal raised as
      `:anomalies/forbidden`, 1 failure.
   3. stratum-lint check, then `--fix` on a copy: no finding. clj-kondo: no error or warning.

## Deployment Plan

No configuration change. A caller that hands `run-pipeline` an `:executor` that is not a `TaskExecutor` now gets an
`:anomalies/incorrect` refusal at the start of the run instead of a run that completes with nothing persisted.

## Related Issues/PRs

1. #3366 makes a governed DAG task whose work never reached the remote fail at its end. This PR stops a run from
   starting with an executor it cannot persist through.

## Checklist

- [x] A run handed a value that is not a `TaskExecutor` is refused before anything is acquired, with a catalog
      message
- [x] The smoke run prints no `persist-failed` warning
- [x] Changed tests use a stub `TaskExecutor`, with test names and testing strings in the standard form
- [ ] Every Copilot finding fixed or answered
