<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(workflow): split configurable into three-layer namespaces

## Overview

`workflow/configurable.clj` used six layers, so stratum-lint reported
SL003 on main. The pre-commit hook blocks any commit that stages the
file. This PR splits it into four namespaces of at most three layers
each. Behavior does not change.

## Layer

Domain (workflow component internals). Base branch: `main`.

## Depends on

Nothing. The follow-up that makes the configurable path name each
failed DAG task (as #2645 did for the runner's DAG path) depends on
this PR, because it edits `dag-failure-error`.

## Motivation

PR #2645 added `dag-finalize/failure-message`, and `execution-dag` uses it.
`configurable/dag-failure-error` still reports a fixed message. That
change could not land, because staging `configurable.clj` fails
stratum-lint. A commit could pass only with
`MINIFORGE_STRATUM_BUDGET_MODE=warn`, which needs operator approval.

## Changes in Detail

Each namespace is one vocabulary, built on the ones below it:

| Namespace | Layers | Holds |
|-----------|--------|-------|
| `configurable-result` | 2 | `zero-metrics`, `phase-error`, `execution-error`, `configurable-success?`, `merge-phase-metrics`, and the phase results built from a loop result (`loop-exception-result`, `build-successful-phase-result`, `build-failed-phase-result`) |
| `configurable-phase` | 2 | The two phase runners: `execute-handler-phase` and `execute-agent-loop` |
| `configurable-dag` | 3 | The plan-to-DAG hand-off: `extract-plan-from-result`, `should-parallelize-plan?`, `build-dag-context`, `execute-dag-for-plan`, `dag-failure-error` |
| `configurable` | 3 | Phase dispatch, stepping and the run loop: `find-phase`, `execute-configurable-phase`, `execute-phase-step`, `run-configurable-workflow` and their helpers |

Namespace dependencies: `configurable` requires `configurable-phase`,
`configurable-dag` and `configurable-result`. `configurable-phase` and
`configurable-dag` require `configurable-result`. Nothing points back up.

Function bodies are copied unchanged. Calls into a moved function gain
the namespace alias. Other edits:

- Functions now called from another namespace became public:
  `phase-error`, `execution-error`, `configurable-success?`,
  `merge-phase-metrics`, `loop-exception-result`, the two
  `build-*-phase-result` functions, `execute-agent-loop`,
  `dag-failure-error` and `should-parallelize-plan?`. Two of them gained
  a docstring, because a caller relies on behavior the name does not
  show: `should-parallelize-plan?` returns the plan, not a boolean, and
  `execute-agent-loop` returns a failed result when the loop throws.
- `execute-agent-loop` keeps its plain `try`. Slingshot 0.12.2's `try+`
  matches a selector against an `ex-info`'s data map, not the exception,
  so a `(catch Exception ...)` under `try+` would let an `ex-info` or a
  `throw+` escape instead of becoming a failed result. Rule 211 lets
  legacy `try` sites wait.
- `execute-configurable-phase` stays in `configurable`. It only
  dispatches to the runners and result builders, so it is Layer 0
  there, and its callers (`configurable-test`,
  `configurable-integration-test`) need no change.
- `continue-after-dag` stays in `configurable`, because it returns the
  run loop's `[:continue ctx]` step value.
- Each new namespace ends with a short rich comment block.
- The `configurable` namespace docstring is unchanged.
- `dag-plan/zero-metrics`'s docstring names `configurable-result`,
  which now holds the alias it described in `configurable`.
- No existing test file changes. The public functions callers use
  (`find-phase`, `execute-configurable-phase`,
  `run-configurable-workflow`) keep their names in `configurable`.

The pinned stratum-lint's `--fix` adds Layer headings to a staged file
that has none and regroups its definitions. The two configurable test
files have none, so keeping them out of the diff also keeps out about
200 lines of regrouping.

### Commit sequence

Commits must stay under 200 reportable lines, and a commit that stages
`configurable.clj` must leave it at three layers or fewer. The split
alone changes 215 reportable lines in that file, so it lands in steps:

1. Add `configurable-result` and `configurable-phase` as copies.
   `configurable.clj` is unchanged.
2. Add `configurable-dag` as a copy.
3. `configurable` calls the new namespaces and drops the copies that
   call other functions in the file.
4. Drop the leftover unused copies in `configurable`, none of which
   calls another function in the file.
5. Update the `dag-plan` docstring.
6. Add tests for the moved paths no test covered.

Each intermediate commit compiles, passes lint, and passes the tests
listed below. The PR as a whole has 578 reportable lines.

## Testing Plan

Behavior does not change, so no existing assertion changes (rule 716).
Moved code is reviewed as new code (rule 720, obligation 6), so the
paths that no test covered on main get tests now, one test namespace
per new namespace:

- `configurable-dag-test`: a plan runs as a DAG only from a successful
  `:plan` phase with parallelization on; the DAG context carries the run
  id, the pre-completed task ids from the run options, and task
  callbacks that reach the phase callbacks as `:dag-task` phases; the
  DAG result folds into the context with pre-completed artifacts first,
  its PR infos, and its metrics. The run context comes from
  `context/create-context`, the DAG result from
  `dag-plan/dag-execution-result`.
- `configurable-phase-test`: a missing handler gives a failed result
  naming the handler; an agent loop that throws gives a failed loop
  result with the `:configurable/phase-execution-failed` message.
- `configurable-result-test`: a failed loop result with no `:error`
  gets `:phase-failed` with the default message.

Each of these mutations, reverted after, fails at least one new test:
the DAG context's run id, pre-completed ids, a callback's task id or
result, the artifact order, the PR infos, the parallelization switch,
the metrics merge, the missing handler's key, the loop exception's
message, and the default failure message.

The existing tests pin the rest:

- `configurable-test`: `find-phase`, `execute-configurable-phase` for an
  agent phase, an agent-:none phase and a handler phase (through
  `execute-agent-loop`, the result builders and `execute-handler-phase`),
  and full runs.
- `configurable-dag-stop-test`: a cancelled DAG records `:dashboard-stop`,
  and a failed DAG records `:dag-execution-failed`. Both run through
  `execute-phase-step`, `execute-dag-for-plan` and `dag-failure-error`.
- `configurable-integration-test` and `financial-etl-test` (project
  tests): runs through the agent loop and through phase handlers.
- `interface-test`: the component interface loads `configurable`.

Run on the JVM with `ai.miniforge.phase-software-factory.verify` loaded
first: the existing 25 tests (113 assertions) and the 6 new ones (18
assertions) pass. Without it,
`test-multi-phase-workflow-execution` errors on main too: its mock
resolves `verify/run-tests!`, which is nil when the namespace is not
loaded. The project test runner loads it.

stratum-lint reports nothing for the four namespaces, and `--fix` leaves
them unchanged. clj-kondo reports no errors or warnings on the final
files.

## Deployment Plan

No deployment. Internal namespaces only; the component interface is
unchanged.

## Related Issues/PRs

- #2645: `dag-finalize/failure-message` and the runner's use of it.
- `docs/pull-requests/2026-12-05-claude-dag-failure-reasons-179647040523262.md`
  names this namespace's SL003 finding as the reason the configurable
  path was left out.

## Checklist

- [x] Each namespace at most three layers; stratum-lint clean
- [x] Function bodies unchanged; only call-site aliases and visibility differ
- [x] No existing test file changed; new tests for the moved paths main left untested
- [x] Each commit under 200 reportable lines; PR under 600
- [x] `bb pre-commit` passes for each commit
- [ ] CI green
- [ ] Copilot review addressed
