<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): planner keeps each task's tests in the task that writes the code

## Overview

The planner prompt told the planner to create a `:test` task for every
`:implement` task (decomposition heuristic 3 and guideline 8), and its worked
example put the unit tests for task `aaa` in a later `:test` task. The
reviewer applies `tests-with-code` (716), which blocks code that arrives
without its tests. Every split plan therefore sends its code tasks back to
the implementer, which writes the tests the later `:test` task was planned
to write.

The prompt now says each `:implement` task writes the tests that pin its
behavior and lists them in `:task/exclusive-files`. A `:test` task is only for
tests that need more than one task's code (cross-component integration) or
for coverage of existing code the spec asks for.

## Motivation

Linux dogfood loop, run of `phase-transition-graph-validator` on `b909773`:

- The plan had task 1 (core, `:implement`), task 2 (unit tests, `:test`) and
  task 4 (integration tests).
- The reviewer blocked task 1: "No test file appears in the diff" (716).
- On its fourth attempt task 1 added
  `components/phase/test/.../transition_graph_test.clj` (313 lines), the
  file task 2 was planned to write.
- After a resume, the re-plan made the same split: tests in their own task D
  after tasks A and B.

Each blocked review costs a review round, an implement round and a verify
run of the full suite (about 15 minutes in that run) before the task can pass.

## Changes in Detail

`components/agent/resources/prompts/planner.edn` (version 2.4.0 → 2.5.0):

1. Decomposition heuristic 3: tests ship in the task that changes the code.
   Do not move a task's tests to a later `:test` task. `:test` tasks are for
   cross-task integration tests or tests of existing code.
2. Heuristic 5 (stratum ordering): stratum 2 is integration (wiring,
   cross-component tests), no longer "integration/tests".
3. Worked example: tasks `aaa` and `bbb` list their own test files and an
   acceptance criterion for them. Task `ccc` becomes a workflow integration
   test that needs both, instead of `aaa`'s unit tests.
4. Task types: `:implement` writes production code and the tests that pin it.
   `:test` covers tests that need more than one task's code, or tests for
   existing code.
5. Guideline 8 (testing strategy) restates heuristic 3 instead of asking for
   a `:test` task per `:implement` task.

## Testing Plan

`prompts-test/planner-prompt-keeps-tests-in-the-implementing-task`:

- The planner prompt contains no instruction to create a `:test` task for
  each `:implement` task.
- In the worked example plan, each `:implement` task's
  `:task/exclusive-files` includes a `_test.clj` file. Only that vector is
  read: the acceptance criteria name the test files too, and would pass the
  check after the files left the vector. The test also asserts the example
  has `:implement` tasks, so a changed heading cannot pass it vacuously.

On `main`'s prompt the test fails three assertions: the instruction, and
both example `:implement` tasks without a test file. With the test paths
removed from both vectors and kept in the criteria, it fails two. `prompts-test` and
`planner-test` pass on this branch (27 tests).

## Deployment Plan

Prompt resource only. The next planner run reads it; no data or config
migration.

## Related Issues/PRs

- `standards/miniforge/workflows/tests-with-code.mdc` (716).
- Linux dogfood loop finding 37.

## Checklist

- [x] Test fails on `main`'s prompt, passes on this branch
- [x] Commit and PR budgets checked
