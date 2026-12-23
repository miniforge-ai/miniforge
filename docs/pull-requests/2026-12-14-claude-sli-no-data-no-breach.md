<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(reliability): an SLI with no observations is left out, not read as a failure

## Overview

`compute-all-slis` returned all seven SLIs for every window, whatever data it
had. An SLI with no observations in the window read 0.0, because `safe-ratio`
returns 0.0 for 0/0. For a success-rate SLI, 0.0 is a total failure.

`compute-all-slis` now returns only the SLIs that have at least one
observation in the window. An SLI with none has no value, so the engine
checks no SLO for it, emits no `sli-computed` event for it, and gives it no
error budget.

## Motivation

The meta loop's metrics store is filled only by `record-workflow-outcome!`,
which records workflow outcomes and failure classes. Phase, gate, tool and
context metrics are never fed, so SLI-2 to SLI-5 and SLI-7 had no
observations in any cycle.

With one completed workflow recorded, a cycle read:

- SLI-1 1.0, and SLI-2 to SLI-7 0.0.
- SLI-3 (inner-loop convergence) 0.0 against its `:critical` target 0.95, and
  SLI-5 (tool success) 0.0 against 0.99.
- Both `:critical` budgets exhausted, so the recommendation was `:safe-mode`.

The engine checks every SLI against both default tiers, `:standard` and
`:critical`. `evaluate-degradation!` on those budgets moves the degradation
manager to `:safe-mode` and calls its `:before-safe-mode!` hook.

In the CLI, `workflow_runner` runs a meta-loop cycle after every run that is
not cancelled. The meta-loop context is process-wide, and
`opsv-control/context` wires `:before-safe-mode!` to OPSV
`stop-supervised-runs!`. So the first workflow that finished in a process put
the meta loop in safe-mode and called the stop hook, on no evidence. N1
§5.5.5 enters safe-mode on an exhausted `:critical` budget or an emergency
stop, and safe-mode pauses in-flight work.

This was found while scoping `work/rn-04-sli-slo-engine.spec.edn`, whose open
part is feeding those metrics from the event stream. Until that lands, the
missing metrics must not read as failures.

## Changes in Detail

`components/reliability/src/ai/miniforge/reliability/sli.clj`:

- `compute-all-slis` builds each SLI through `observed-sli`, which returns
  nil unless the window holds an entry that the SLI's computor counts:
  - SLI-1: a workflow in a terminal status (`terminal-workflow?`), the
    entries `compute-workflow-success-rate` divides by.
  - SLI-2: a phase with a duration (`has-duration?`).
  - SLI-3: a phase with `:iterations`, the entries
    `compute-inner-loop-convergence` divides by.
  - SLI-4 to SLI-7: any entry in the window.
- A running workflow or a phase with no duration or iterations is not an
  observation, matching what each computor counts.
- The observation check and the value share one cutoff. `compute-all-slis`
  reads the clock once, as `now-ms`, and passes it to `observed-sli` and to
  each computor. Before, each `filter-by-window` call read the clock itself,
  so an entry that left the window between the check and the computation
  passed the check and then read as an empty window's 0.0: the same false
  breach this PR removes. `filter-by-window` now takes `now-ms`, and the
  seven computors `compute-all-slis` uses take it as an optional third
  argument; their two-argument form reads the clock as before.
  `compute-failure-distribution`, which `compute-all-slis` does not use, keeps
  its two-argument form.
- `compute-unknown-failure-rate` (SLI-6) counts unknown failures over all
  failures directly instead of going through
  `compute-failure-distribution`. The result is the same; this keeps the
  file within three strata.
- The namespace docstring names the three layers.

`components/reliability/src/ai/miniforge/reliability/interface.clj`: the
`compute-all-slis` docstring says it returns one result per observed SLI, at
most seven, all with windows ending at the same `now-ms`. The computor
docstrings show the optional `now-ms` argument.

### Behavior changes

- `compute-all-slis` with no observations returns `[]`, not seven 0.0
  results.
- `compute-cycle!` emits `sli-computed`, checks SLOs and computes budgets
  only for observed SLIs. `:cycle/sli-count` in the meta loop's cycle
  result counts observed SLIs only.
- An SLI that has observations is computed exactly as before.
- `compute-all-slis` and the seven computors it uses accept an optional
  `now-ms` that ends the window. Existing two-argument calls are unchanged.

## What this does not change

- It does not feed phase, gate, tool or context metrics to the meta loop.
  That is the rn-04 spec's remaining work.
- One failed workflow with no other data still reads SLI-1 0.0 and breaches
  its `:critical` target. That is an observation, not missing data. Whether
  an SLO needs a minimum number of observations before it can breach is a
  separate decision.
- SLO targets, tiers, budget arithmetic and degradation policy are
  unchanged.

## Testing Plan

- `sli_test.clj` `compute-all-slis-test` covers:
  - no metrics;
  - one completed workflow;
  - a running workflow with a phase that has no duration or iterations;
  - an observation outside the window;
  - every source present, checking all seven names and values;
  - a fixed `now-ms` with an entry at a fixed past instant: one millisecond
    inside a one-hour window it is counted with value 1.0; exactly one window
    old it is left out.
- `engine_test.clj` `compute-cycle-leaves-out-slis-with-no-observations`
  records one completed workflow and checks:
  - only SLI-1 is computed;
  - there are no breaches;
  - the recommendation is `:nominal`;
  - `evaluate-degradation!` stays `:nominal`;
  - the `:before-safe-mode!` hook is not called.
- With `sli.clj` from main restored, these tests fail 9 assertions, including
  the stop-hook assertion.
- With only the SLI-1 computor reading the wall clock instead of `now-ms`,
  the fixed-`now-ms` test fails: SLI-1 is reported with 0.0, the race's
  result.
- Reliability component (6 namespaces) and `ai.miniforge.agent.meta.loop-test`:
  45 tests, 155 assertions, 0 failures.
- clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files`: clean.

## Deployment Plan

No configuration or data migration. The next meta-loop cycle after deploy
computes only observed SLIs.

## Related Issues/PRs

- `work/rn-04-sli-slo-engine.spec.edn`: feeding the missing metrics from the
  event stream.
- N1 §5.5 (SLIs and SLOs), §5.5.5 (degradation modes).

## Checklist

- [x] Tests pass for the changed component and the meta loop
- [x] Pre-commit validation passes (no `--no-verify`)
- [x] New behavior has tests, and they fail without the fix
- [x] Linting passes
- [x] PR doc created
- [x] Focused PR (one concern)
