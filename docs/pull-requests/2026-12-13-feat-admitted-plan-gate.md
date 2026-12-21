<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: `bb qualify pipeline/admitted-plan` runs the admitted-plan gate

## Layer

Test code: the ETL base's qualification scenarios and a project test, plus one entry in the gate registry.

## Overview

`bb qualify pipeline/admitted-plan` runs one plan through the local API, a recording backend and a fresh JVM. It runs
the probes for what those runs cannot show. Its report has one result per #2435 acceptance row.

## Motivation

The code for #2435 landed in #2744, #2751, #2764, #2810, #2815 and #2817, with unit tests. This gate adds a
repeatable command and a report tied to a build.

## Changes in Detail

In `bases/etl/test/ai/miniforge/etl/qualification/`:

1. `admitted-plan-criteria`: one result per criterion, judged from the runs and probes.
2. `admitted-plan`: the gate, `observe`, which makes every run and probe, the scenario and `-main`.

Elsewhere:

1. `resources/qualification/gates.edn` registers the gate, and the ETL qualification catalog gets its messages.
2. The gate's test in `projects/data-foundry` replaces the fresh-JVM test there. It starts the same JVM and judges
   the same facts.

Criteria and the acceptance rows they cover:

1. `stable-admission` (row 1, and "without executing a function" in row 2): the plan is valid and versioned. The
   same request gives the same plan, and other inputs under its key are a `:conflict`. Six altered JSON texts each
   decode to `:invalid-input`. Two of them hold a form that sets a system property if a reader runs it; the
   property must stay unset.
2. `fresh-jvm` (row 2): another process, given only the JSON, decodes the same plan, admits the request to the same
   identity and records the same run. The JSON holds no credential. The fresh process, which has the variable,
   resolves it when it connects; this process does not.
3. `stage-outcomes` (row 3): one stage runs on its own five times. It succeeds, rejects a record, fails as transient,
   fails as permanent, or is cancelled before it connects. Each artifact reference must have its kind, its record
   count and the id of the stage that made it.
4. `stable-children` (row 4): two attempts at the spawning stage and all three runs give the same child ids. They are
   the ids derived from the parent's id and the children's names.
5. `parity` (row 5): the local API and the recording backend record the same run. It has the plan's stages under the
   plan's ids, and the children derived from them. Each waited for the stages that the fixture names. The run and each
   of its stages completed. It published exactly the records with a title and rejected the one without. Submitted
   twice, the plan ran once: no run binds before the second submit has answered, and one run is live then.
6. `refused-before-effect` (row 6): an unknown spawn fn and an unknown rule type are refused with no connector call.
   `run-pack` refuses a backend it does not have and runs the same pack on `:local`.
7. `temporal-free` (row 7): the plan and stage bricks, the ETL base and the Babashka entry points do not name
   `io.temporal` or `temporal-sdk`. Each listed path must hold at least one file.

## Testing Plan

1. `admitted-plan-gate-integration-test`, in `projects/data-foundry`, with a real fresh JVM:
   1. `run-gate!` with a pinned clean build writes a report with verdict pass and every criterion passing, in gate
      order. This took 41 s on a busy machine.
   2. Fifty-two tampered observations each fail their criterion with a reason. Forty-three change one value or drop one
      piece of evidence. Nine change all three runs the same way, which comparing them alone would not catch.
   3. Without any one of the ten parts of the evidence, the harness still gets every criterion judged, and the gate
      fails.
2. `admitted-plan-test`: the gate is a valid `Gate`, and `gates.edn` maps its id to this namespace, which has a
   `-main`.
3. Twelve mutations of the product code, each judged by the whole gate. Unmodified code fails no criterion.

   | Mutation | Criteria that fail |
   | --- | --- |
   | Child ids are random | fresh-jvm, stable-children, parity |
   | A conflicting request is accepted | stable-admission |
   | The stage decoder runs code | stable-admission |
   | The pipeline decoder runs code | stable-admission |
   | Every submit starts a run | fresh-jvm, parity |
   | Every submit starts a run, and the second waits two seconds before it binds | fresh-jvm, parity |
   | An unknown backend falls back to local | refused-before-effect |
   | Preflight reports no problem | refused-before-effect |
   | Every failure is permanent | stage-outcomes |
   | Cancellation is ignored | stage-outcomes |
   | Rejected records are not counted | stage-outcomes, parity |
   | A plan source file names `io.temporal` | temporal-free |

4. `bb qualify pipeline/admitted-plan`: verdict pass, 7 of 7 criteria. The gate record on the PR names the commit.

## Deployment Plan

None. Test code and a registry entry.

## Related Issues/PRs

Gate evidence for #2435 (tracker #2421). Stacked on the PR that adds the probes, which is stacked
on the PR that adds the runs.

## Checklist

- [x] Each acceptance row has a criterion judged from recorded runs.
- [x] Each criterion fails when its evidence is wrong, and when the product code breaks what it checks.
- [x] No criterion passes on missing evidence.
