<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): the implementer sees every earlier gate denial, not only the latest

## Overview

A gate-denied phase stores its structured failures on its phase result, and
`[:execution/phase-results <phase>]` keeps only the latest attempt. The
implement phase builds its repair task from that slot, so each retry saw only
the newest denial. A fix for one rule could undo the fix an earlier round
asked for, and the task could cycle between two denials until the redirect
cap.

The run now keeps every denial in `:execution/gate-failure-history`. The
implement phase passes the denials the latest one does not repeat as
`:task/earlier-gate-failures`, and the implementer prompt renders them in
their own section after the current denial.

## Motivation

Linux dogfood loop, run 6b of `phase-transition-graph-validator`, task A
(sub-workflow `10cf4799`). `policy-verify` denied six verify rounds between
23:10Z and 01:00Z:

| Round | Denied |
|-------|--------|
| 1 | `config-as-data`: `terminal-states` documented as configurable but hard-coded |
| 2 | `config-as-data`: config read with no schema validation |
| 3 | `exceptions-as-data`: `throw` at namespace load for an invalid config |
| 4 | `config-as-data`: inline predicate, invalid config silently replaced by the fallback |
| 5 | `config-as-data`: invalid config silently ignored, no fail-fast |
| 6 | `exceptions-as-data`: `throw` at namespace load, now in `interface.clj` |

Round 6 repeats what round 3 denied. Rounds 4 and 5 removed the throw because
round 3 said so; round 6 brought it back because only round 5's denial was in
the prompt. Both standards were satisfiable at once (validate at the config
boundary and return an anomaly), but no single prompt held both constraints.
Each round cost a full verify run of the suite (15–20 minutes) before the
policy gate ran.

## Changes in Detail

- `workflow/execution_lifecycle.clj`: `record-gate-failures` appends
  `{:phase :gate-failures}` to `:execution/gate-failure-history` when a phase
  result carries `:phase/gate-failures`. `process-phase-result` calls it right
  after recording the phase result.
- `workflow/context.clj`: the context key catalog documents the new key. It is
  not in `persisted-execution-keys`, so a resumed run starts with an empty
  history.
- `phase-software-factory/implement_context.clj`: `earlier-gate-failures`
  returns the history's gate errors, oldest first, each once, without any the
  current denial (`prior-gate-failures`) already carries, folded back into
  `{:gate :errors}` maps. It compares one `[gate error]` pair at a time: a
  gate's error list changes between rounds, so whole gate results rarely
  match.
- `phase-software-factory/implement.clj`: `build-implement-task` sets
  `:task/earlier-gate-failures` when there are any.
- `agent/implementer/prompt.clj`: `format-gate-failures-section` takes its
  header and intro message keys, so the current and earlier denials share one
  renderer. `task-sections` claims `:task/earlier-gate-failures` when it is
  non-empty, right after `:task/gate-failures`, so the prompt-sections
  telemetry matches what renders.
- `repo-index` `en-US.edn`: header and intro for the earlier-denials section.

## Testing Plan

- `gate-failure-history-test` (new):
  - Two denied verify rounds and a clean implement result leave both denials
    in the history, oldest first, while the phase result holds only the
    latest.
  - A result without gate failures adds no history key.
  - A real `run-pipeline` whose policy pack denies the phase records that
    denial in the history.
- `implement-test/earlier-gate-denials-reach-the-rendered-prompt-test`:
  - Given a history of round 1, round 2, then round 1 again, with round 2 current,
    the task carries round 2 as current and round 1 once as earlier.
  - The rendered prompt carries both.
  - A history that holds only the current denial adds no earlier key.
- `implement-test/earlier-gate-denials-are-compared-per-error-test`: one
  gate's rounds `[A B]`, `[A]`, then `[B]` current give `A` once as earlier
  and `B` only as current.
- `implementer-task-sections-test`:
  - Earlier denials are claimed after the current one and render under their
    own header after it.
  - An empty vector is neither claimed nor rendered.

Each of five mutations fails at least one of these tests:

1. Drop the `record-gate-failures` call.
2. Drop `distinct`.
3. Drop the removal of the current denial.
4. Drop the `task-sections` predicate.
5. Compare whole gate results instead of `[gate error]` pairs.

The affected namespaces pass.

## Deployment Plan

Runtime-only. The history lives on the in-memory execution context; no
checkpoint, event or config shape changes.

## Related Issues/PRs

- Linux dogfood loop finding 40.
- `standards/miniforge/foundations/config-as-data.mdc` (007) and
  `exceptions-as-data.mdc` (005), the two rules the run cycled between.

## Checklist

- [x] Regression tests fail on `main`'s behavior and pass here
- [x] Commit and PR budgets checked
- [x] Stratum-lint clean on every changed file
