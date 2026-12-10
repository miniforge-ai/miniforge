<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: `bb qualify pipeline/preflight` runs the strict-preflight gate

## Overview

The first registered qualification gate. `bb qualify pipeline/preflight` runs
the preflight fixtures (added in the PR this one is stacked on), judges what
they did against each #2422 acceptance row, and writes a report with one
result per row. Each result holds the fault fixtures it judged and the runs
it judged them by: connector calls, preflight problems, stage runs and
whether anything was published.

## Motivation

The code for #2422 landed in #2444, #2446, #2448, #2452, #2454 and #2470.
What was still open was the gate evidence: a repeatable command and a
machine-readable report tied to the build, config and fixture hashes, with
the injected faults, the observed state, and pass or fail for every
criterion. Unit tests alone do not provide that record.

## Changes in Detail

1. Gate scenario, in `bases/etl/test/ai/miniforge/etl/qualification/`:
   1. `preflight-fixtures`: the groupings the criteria and the report use:
      every refusal fixture, the broken-rule fixtures, and the fixture map
      hashed into the report.
   2. `preflight-criteria`: one result per criterion. A missing run fails
      its criterion. `:criterion/faults` lists only fault fixtures; control
      runs go in the observed state. On the ETL path the resolver mints
      stage ids, so the id is checked to be a UUID; on the runner path it
      must equal the fixture's.
   3. `preflight`: the gate (`:pipeline/preflight`, issue 2422, six
      criteria), the scenario, and `-main` per the registry contract.
   4. `messages` and a test-resources catalog for the gate title, criterion
      descriptions and failure reasons (rule 050).
2. `resources/qualification/gates.edn`: the first entry,
   `:pipeline/preflight`, with aliases `[:dev :test]`.
3. Wiring: `bases/etl/test-resources` on the root `:test` alias, the etl
   base's `:test` alias and the data-foundry project's `:test` alias;
   `qualification` as a test-only dependency of the data-foundry project
   (`workspace.edn` `:necessary`).

Criteria and the acceptance rows they cover:

1. `:preflight/before-io` (row 1): every refusal fixture is refused with no
   stage run and no connector call, naming exactly its problem; every
   control runs and publishes. Both connectors' call recordings must be
   present: a missing recording is not evidence of no call.
2. `:preflight/structured-refusal` (row 2): the four named faults, on both
   paths, each name the stage and the missing capability. Through the
   runner, the sink is never called. Through the ETL entry point, which
   exposes no call counts, nothing is scheduled and `:published?` is
   recorded as false; a missing `:published?` fails.
3. `:preflight/explicit-pass-through` (row 3): declared pass-through runs
   with `:pass-through? true` on its stage run, on both paths and for a
   spawned child; undeclared stages are refused; a spawned child with no
   processing fails as a configuration error, and its recorded sink calls
   hold no publish.
4. `:preflight/rule-execution-error` (row 4): each broken rule fails its
   stage with `:error-kind :execution` and only the expected rule-error
   kind, and its recorded sink calls hold no publish; a missing sink-call
   record fails. The accepting and rejecting rules complete and publish
   with no rule errors, and their quality reports cover every input record
   and reject exactly the fixture's `:fixture/rejected` records.
5. `:preflight/shipped-packs` (row 5, packs): every listed pack has
   exactly one validation result and validates through the ETL entry
   point, and no pack on disk is left out of the list.
6. `:preflight/stage-docs` (row 5, docs): the user guide has the required,
   optional, spawned-stage and broken-rule sections and names every problem
   kind the fixtures produced.

## Testing Plan

1. `preflight-test`:
   1. The gate is a valid `Gate`, and `gates.edn` maps its id to this
      namespace, which has a `-main`.
   2. `run-gate!` with a pinned clean build writes a report with verdict
      pass and every criterion passing in gate order. This runs the
      harness's own check that the output is plain data.
   3. Twenty-eight tampered observations each fail their criterion with a
      reason. They cover each check: a missing or failed control, a source
      opened, a fault scheduled, a sink opened, an ETL run that published,
      named no problem or named a non-UUID stage id, a missing receipt on
      either path, a child that ran, a wrong error kind or rule-error kind,
      a rejection reported as a rule error, a rejecting rule that rejected
      nothing, a missing quality report, a missing source or sink call
      recording, a missing ETL `:published?`, a missing, invalid or
      unlisted pack, an undocumented problem kind and no user guide.
      Against the criteria before this change, each of the nine rows added
      for review findings passes when it should fail.
2. By hand: `bb qualify pipeline/preflight` on a clean tree at 93fba9b8b
   reports verdict pass, 6 of 6 criteria passed, exits 0 and writes the
   EDN and JSON report under `target/qualification/pipeline.preflight/`.

Known limits:

1. ETL problems carry stage ids the resolver mints per run, so two reports
   on the same build differ in those ids. The fixture and config hashes do
   not change.
2. Row 4 is shown through the pipeline runner only. `run-pack` delegates to
   `execute-pipeline`, so the ETL path runs the same rule handling.

## Deployment Plan

None. Test code and a registry entry.

## Related Issues/PRs

Gate evidence for #2422 (tracker #2421). Stacked on #2737, which adds the
preflight fixtures and runs and is stacked on #2578 (`bb qualify` and
the registry).

## Checklist

- [x] Each acceptance row has a criterion judged from recorded runs.
- [x] Faults are injected per fixture; the report records the fixtures and
      the observed state.
- [x] A criterion fails when its evidence is wrong, not only when a run is
      missing.
