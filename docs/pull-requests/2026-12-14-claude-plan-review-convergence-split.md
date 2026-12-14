<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(phase-software-factory): split plan.clj and review_convergence.clj to three layers

## Overview

Two `phase-software-factory` namespaces each use four layers, one over the
three-layer limit. Each gives up one self-contained chain to a new namespace:

1. `plan.clj` → `plan_agent.clj`: the planner-agent path
   (`plan-from-agent` and the three helpers only it calls).
2. `review_convergence.clj` → `review_convergence_config.clj`: validation of
   the convergence config keys.

Every moved form is unchanged apart from its stratum number and, in the config
namespace, the `conv/` prefix on the two defaults it reads. No behavior
changes.

The last commit is not a move. It adds a `(comment …)` block of REPL samples
to the two new namespaces and to `review_convergence.clj`, which rule 210 asks
of a namespace that is created or edited, and corrects `build-planner-task`'s
docstring: it named `:task` and `:rules-manifest` as the return keys and left
out `:codex-outcome`, which `plan-from-agent` reads.

## Motivation

The pre-commit stratum-lint fails a commit that stages a file using more than
three layers, and `--fix` cannot split a namespace. Both files are over the
limit on `main`, so no change to either can be committed as it stands.

A follow-up change edits both: it moves each phase's termination reason into
its phase map so the workflow runner's `:workflow/phase-completed` carries it,
and stops the phases from publishing that event a second time. The split comes
first, on its own, so the follow-up's diff is only its own change.

## How this PR was made

1. Each moved form was cut from the old file text and placed in the new file
   unchanged.
2. A check that nothing else changed. The old file (from `main`) and the
   old-plus-new files were read with edamame, metadata stripped, the
   `conv/` and `plan-agent/` aliases normalized, and the forms compared as
   multisets: 24 of 24 match for `review_convergence`, 12 of 12 for `plan`.
3. Stale names: the moved names were searched across the repo. One comment in
   `review_convergence.clj` and two active specs in `work/` named the old
   location and are updated. `docs/pull-requests/` and `work/done/` are
   history and left as written.

## Changes in Detail

### `plan.clj` and the new `plan_agent.clj`

`plan_agent.clj` takes `validate-dag-readiness` (still private),
`build-planner-task`, `create-streaming-callback` and `plan-from-agent`, with
the requires only they use (`codex-pin`, `knowledge-helpers`, `agent`).
`plan.clj`'s `enter-plan` calls `plan-agent/plan-from-agent`. What remains in
`plan.clj` is three layers:

| Layer | Defs |
|-------|------|
| 0 | `default-config`, `plan-from-spec-tasks`, `leave-plan`, `error-plan` |
| 1 | `enter-plan` |
| 2 | the `:plan` interceptor `defmethod` |

`plan_agent.clj` is two: the three helpers, then `plan-from-agent`.

### `review_convergence.clj` and the new `review_convergence_config.clj`

`review_convergence_config.clj` takes `ReviewConvergenceConfigSchema` and
`convergence-config-candidate` (both still private),
`validate-convergence-config-result` and `validate-convergence-config!`. It
reads the two fallbacks, `default-warning-churn-policy` and
`default-max-warning-only-cycles`, from `review-convergence`, where they stay
beside the other defaults. `review_convergence.clj` drops the `anomaly`,
`messages` and `malli` requires that only the moved code used, and is left
with three layers: the defaults and pure helpers, `build-review-cause`, and
`compute-review-decision`.

`review.clj` calls `conv-config/validate-convergence-config!` at load, as
before.

### Tests

Only the namespace each test calls changes:

- `plan_test.clj`: `build-planner-task` through `plan-agent`.
- `plan_dag_activation_test.clj`: `#'plan-agent/validate-dag-readiness`; the
  test no longer requires `plan`.
- `review_convergence_config_test.clj`: the schema var and
  `validate-convergence-config-result` through `review-convergence-config`.

### Specs

- `work/plan-from-agent-dag-wiring.spec.edn`: names
  `ai.miniforge.phase-software-factory.plan-agent` as `plan-from-agent`'s
  namespace.
- `work/planner-convergence-and-artifact-submission.spec.edn`:
  `plan-agent/validate-dag-readiness` in its two mentions.

## Testing Plan

- `clj-kondo` on every changed `.clj` file: 0 errors, 0 warnings.
- `bb lint:stratum-files` on every changed `.clj` file: clean, no rewrite.
- The form comparison described above.
- `clojure -M:dev:test` on all 37 `phase-software-factory` test namespaces:
  375 tests, 1421 assertions, 0 failures, 0 errors.
- Each new REPL sample evaluated: it returns what its comment says.

## Deployment Plan

No runtime change. Merge when the gates pass.

## Related Issues/PRs

- The follow-up that makes the workflow runner the only publisher of the
  phase lifecycle events.
- A companion PR gives `components/phase`'s `interface.clj` and
  `telemetry.clj` their stratum metadata, for the same follow-up.

## Checklist

- [x] No behavior change: moved forms identical before and after
- [x] REPL samples evaluated
- [x] Every reference to a moved name updated, specs included
- [x] Stratum-lint clean on every changed file
- [x] Commit and PR budgets checked
