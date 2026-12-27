<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# chore(work): rewrite rn-13 to N2 §13.6.5 success predicates

## Overview

Rewrites `work/rn-13-success-predicates.spec.edn` (version 2.0.0) so the spec
asks for what N2 §13.6.5 defines: the six predicate types with N2's argument
keys, a required `:predicate/description`, `:custom-fn` resolved by name from
a registry of functions, and the evaluation recorded with the task. The
predicate is evaluated where the workflow DAG turns a sub-workflow result into
a task result.

## Motivation

Version 1.0.0 did not match N2:

- It listed `:schema-valid`, `:metric-threshold` and `:composite`, which N2
  does not define, and dropped `:artifact-exists`, `:file-changed` and
  `:test-passed`, which it does.
- It used `:predicate/config` where N2 has `:predicate/args`, and had no
  `:predicate/description`.
- It let `:custom-fn` run a form taken from the predicate. The maintainer
  decided `:custom-fn` uses registered named functions and nothing is
  evaluated.
- It pointed the wiring at dag-executor's `run-scheduler`, which no
  production code calls, so a predicate would never have been evaluated.

## Changes in Detail

| File | Change |
|------|--------|
| `work/rn-13-success-predicates.spec.edn` | Version 2.0.0: N2 §13.6.5 shape and six types; pure evaluator that returns an evaluation record and never throws; `:custom-fn` looks up `:fn-ref` in a caller-supplied registry; `plan-task->dag-task` carries `:task/capabilities`; `dag_task_execution.clj` evaluates the predicate after a successful sub-workflow and fails the task with `:success-predicate-failed`; the record goes on the task result so the `:dag/task-completed` and `:dag/task-failed` events carry it. The producers that do not yet keep a predicate's inputs are changed: implement's stored artifact gets `:artifact/type :code`, `record-phase-artifacts` keeps each phase artifact's type and `:code/file-paths`, and verify keeps the test process's `:exit-code` in its result's `:metrics`. The `:custom-fn` registry is the run option `:dag/predicate-fns`, read from `:execution/opts`, where `create-context` keeps run options. Eleven acceptance criteria, two of them wiring tests: one on the result shapes the phases store, one supplying the registry through runner options. `:spec/priority` medium, theme `reliability-taxonomy`, replacing the legacy `:priority`; `:workflow/type :simple` becomes `:spec/workflow-type :canonical-sdlc` |
| `work/QUEUE.md` | Regenerated |
| `docs/pull-requests/2026-12-23-claude-rn-13-n2-predicates.md` | This doc |

## Testing Plan

- The spec reads as EDN and `bb work:queue` lists it under Reliability
  taxonomy.
- Each name the spec cites exists on main: `plan-task->dag-task` (it keeps
  only named keys, so `:task/capabilities` is dropped), `workflow-result->dag-result`
  and `run-mini-workflow` in `dag_task_execution.clj`, and
  `emit-dag-task-completed!` / `emit-dag-task-failed!`, which put the
  result's `:data` / `:error` in `:dag/result`.
- The predicate inputs were traced to what a sub-workflow result holds on
  main. `record-phase-artifacts` in `execution_lifecycle.clj` keeps only
  `:status`, `:environment-id`, `:summary` and `:metrics`;
  `lightweight-curated-artifact` in `implement_result.clj` replaces
  `:code/files` with `:code/file-paths` and sets no `:artifact/type`; and
  verify's stored result holds `:verify/tests-passed?` and test counts, while
  the exit code is read by the two test runners (`run-tests!` and
  `run-tests-in-capsule!`) and kept by `parse-test-output` only for a run it
  could not count or read, never for one that passed. The spec names the
  producer change for each, and requires both runners to keep the exit code.
- `run-scheduler` has no caller outside dag-executor's interface and tests.

## Deployment Plan

None. Spec only. After merge the spec is rerun through the dogfood loop.

## Related Issues/PRs

- N2 §13.6.5 Success Predicates, N2 §13.6.1 Capability Contract Schema.

## Checklist

- [x] Names functions and keys, not line numbers
- [x] One observable behaviour per acceptance criterion
- [x] No code changes
