<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(workflow): delete the unused workflow.monitoring namespace

## Overview

The previous change removed the per-phase supervision poll, the only caller of
`ai.miniforge.workflow.monitoring`. This change deletes that namespace, its unit
tests, its message and the runbook rows for the two anomaly categories only it
produced. It also deletes the four integration tests left in
`meta_agent_test`, and moves the two of their assertions that no other test
made into `runner_test`.

## Motivation

Nothing requires `workflow.monitoring` since the previous change, so it and the
tests that exercise only it are dead code. The workflow component's part of the
removal was split in two so each PR stays under the 600-line PR budget, as the
maintainer directed.

## Changes in detail

- `components/workflow/src/ai/miniforge/workflow/monitoring.clj` is deleted:
  supervisor creation (only `:progress-monitor` was accepted), the health
  check, and `handle-supervision-halt`, which published
  `:meta-loop/halt-requested` and returned
  `:anomalies.workflow/halted-by-supervision`. An unknown supervisor id threw
  with `:anomalies.workflow/invalid-supervisor`.
- `components/workflow/test/ai/miniforge/workflow/monitoring_test.clj` is
  deleted with it.
- The workflow message catalog loses `:supervision/unsupported-supervisor`. The
  other `:supervision/*` messages stay; the supervision FSM in
  `supervision.clj` uses them.
- `docs/runbooks/anomaly-convergence.md` loses the rows for
  `:anomalies.workflow/invalid-supervisor` and
  `:anomalies.workflow/halted-by-supervision`; no code produces either.
- `projects/miniforge/integration/ai/miniforge/workflow/meta_agent_test.clj` is
  deleted. Its four tests run a plan-then-done pipeline whose
  `:workflow/meta-agents` setting nothing has read since the previous change.
  They assert that the run completes with a successful response chain, a
  completed FSM state, a token count and an artifacts vector. `runner_test`
  already asserts the FSM state (`fsm-state-tracked-test`) and the token count
  (`metrics-accumulated-test`).
- `runner_test.clj`: the completion case of `fsm-state-tracked-test` also
  asserts that the run's response chain succeeded and that its artifacts are a
  vector.
- `projects/miniforge/integration/README.md` runs the tests with
  `bb test:integration`, and its tree lists the two tests the directory holds.
- `work/exception-cleanup-inventory.md` drops the two `monitoring.clj` rows and
  the file from the workflow PR lists. The workflow count goes from 26 to 24,
  `:fatal-only` from 96 to 95, `:ambiguous` from 37 to 36, and the component
  total from 332 to 330.

## Testing plan

Run as root in a Linux container, with main merged in:

- Workflow component suite: 1226 tests, 5107 assertions, 0 failures, 0 errors.
- `bb test:integration`: the agent-environments, data-foundry and job-service
  projects pass (84, 3 and 35 tests). The miniforge project ran 1089 tests with
  11 failures, all in `stop-tree-integration-test`,
  `environment-deadline-integration-test` and
  `agent-process-exit-integration-test`. This change touches none of them. The
  same three namespaces also fail on main in this container, with 11 failures
  in the same process-stop timing tests.
- In the same run, `cancel-reaches-llm-test`, `initial-attempt-integration-test`
  and `run-authority-safety-test` pass.
- `git grep` finds no reference to `workflow.monitoring`, `meta-agent-test`,
  `:supervision/unsupported-supervisor`,
  `:anomalies.workflow/invalid-supervisor` or
  `:anomalies.workflow/halted-by-supervision` outside `docs/pull-requests` and
  `docs/archive`.
- clj-kondo reports no errors or warnings on `runner_test.clj`.

## Deployment plan

No migration.

## Related work

Later changes remove the pieces outside the workflow component that only the
poll used: the `:workflow/meta-agents` schema entry, the
`meta-loop-halt-requested` event constructor, and the agent component's
coordinator, progress-monitor agent and their tests and docs.

## Checklist

- [x] No commented-out tests
- [x] Removed code's tests removed with it
- [x] Docs updated (runbook, integration README, exception inventory)
- [x] Focused PR
