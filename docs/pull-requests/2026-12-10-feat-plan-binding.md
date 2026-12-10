<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(pipeline-config): bind an admitted plan for execution

## Overview

`pipeline-config/bind-plan` turns a plan from pipeline-plan admission
(#2744) into a pipeline the runner can execute. It checks that the
environment and inputs the worker was handed are the ones admission
hashed, then resolves each plan stage against the worker's connectors,
datasets, rule registry and environment. The plan's run id, stage ids and
dependencies carry through unchanged. This is the second part of A4 in
issue #2435. The first part, the single-stage executor that runs a bound
stage, is #2751.

## Motivation

Admission produces a plan of plain data: stage ids, dependencies, configs
and hashes, with no functions, connectors or credentials. A worker has to
attach those before `execute-stage` or `execute-pipeline` can run it.
The existing path, `resolve-pipeline`, mints new random stage and pipeline
ids on every call, so a pipeline resolved from raw EDN cannot be matched to
an admitted plan or replayed under the same ids. Binding must also not
run with an environment or inputs other than the ones admitted.

## Changes in Detail

1. `resolver/resolve-stage-refs` is the per-stage resolution that
   `resolve-pipeline` did inline: connector ref, input and output
   datasets, the environment's stage config merged into the stage's own,
   and quality pack rules. `resolve-pipeline` now maps dependency names to
   its minted ids and then calls it. Its behavior is unchanged.
2. `plan-binding/bind-plan plan supplied resolution-context`:
   1. `supplied` is `{:environment <as written> :inputs <map>}`. Each must
      content-hash to the plan's `:plan/hashes` entry. An absent value
      hashes as an empty map, as admission hashed it. A mismatch returns a
      schema failure whose anomaly is `:invalid-input` and whose
      `:bind/mismatch` names `:environment` or `:inputs`.
   2. Only after the check does it interpolate `${VAR}` placeholders in the
      environment, so credentials resolve on the worker and never enter the
      admitted plan or its hash.
   3. It resolves every `:plan/stages` entry with `resolve-stage-refs`
      against the worker's context, using stage configs from the
      interpolated environment.
   4. The pipeline is `:plan/pipeline` with `:pipeline/id` set to the
      plan's run id and the resolved stages. Nothing is minted, so binding
      the same plan twice gives equal pipelines.
3. The interface exports `bind-plan`. The interface had no `:stratum`
   metadata, so editing it arms the stratum autofix on the whole file;
   that autofix is its own commit with no behavior change.
4. `pipeline-config` depends on `content-hash`, and its tests on
   `pipeline-plan`, so the fixture plan comes from `admit`.

Not in this PR: a caller that binds a decoded plan and runs it. The ETL
runner keeps its `resolve-pipeline` path.

## Testing Plan

1. `plan-binding-test`, with a plan from `pipeline-plan/admit`:
   1. The bound pipeline passes `validate-pipeline`, carries the plan's run
      id, stage ids and dependencies, and equals a second binding.
   2. The connector ref, both stages' datasets, the environment's stage
      config and a custom quality rule resolve against the worker's
      context.
   3. A changed or missing environment and changed or missing inputs are
      each refused as `:invalid-input`, naming the field.
2. The existing `pipeline-config` tests and the ETL base tests pass.
3. Mutation checks: no hash check, inputs unchecked, refs left unresolved
   and freshly minted stage ids each fail a test.

## Deployment Plan

None. Nothing calls `bind-plan` yet, and `resolve-pipeline` behaves as
before.

## Related Issues/PRs

Part of #2435 (tracker #2421). Stacked on the A3 admission PR #2744, whose
plan it binds; #2751 runs the bound stages.

## Checklist

- [x] An admitted plan binds to the worker's refs, rules and environment.
- [x] The plan's ids carry through; binding mints nothing.
- [x] An environment or inputs other than the admitted ones are refused.
- [x] Placeholders resolve on the worker, after the hash check.
