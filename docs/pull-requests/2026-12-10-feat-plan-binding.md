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
run with an environment or inputs other than the ones admitted, and the
only environment loader, `load-env-config`, interpolated `${VAR}`
placeholders as it read, so a worker could not get the environment as
written that admission hashes.

## Changes in Detail

1. `resolver/resolve-stage-refs` is the per-stage resolution that
   `resolve-pipeline` did inline: the environment's stage config merged
   into the stage's own, then connector ref, input and output datasets and
   quality pack rules. `resolve-pipeline` now maps dependency names to its
   minted ids and then calls it. One behavior change: rule resolution used
   to test the stage's own config before the merge, so a quality pack that
   only the environment supplied stayed an unresolved descriptor. It now
   runs on the merged config.
2. `plan-binding/bind-plan plan supplied resolution-context`:
   1. `supplied` is `{:environment <as written> :inputs <map>}`. Each must
      first pass admission's value checks, through the new
      `pipeline-plan/plain-value?`: content hashing collapses some
      distinct values (`#{1 1.0}` prints as `#{1.0}`, so it hashed like an
      admitted `#{1.0}`), throws on others, and orders a set whose vectors
      mix kinds in one position by insertion. A failing value returns an
      `:invalid-input` schema failure whose `:bind/not-plain-data` names
      the field. Each must then content-hash to the plan's `:plan/hashes`
      entry. An absent value hashes as an empty map, as admission hashed
      it. A mismatch returns a schema failure whose anomaly is
      `:invalid-input` and whose `:bind/mismatch` names `:environment` or
      `:inputs`. Last, the environment's `:env/stages`, if present, must
      map stage names to config maps (or nil): admission requires only
      that the environment is a map, so `{:env/stages {"Ingest" 42}}` is
      admitted and its hash matches, and merging `42` into the stage
      config would throw. Another shape returns an `:invalid-input`
      failure whose `:bind/malformed` is `:environment`. So does each plan
      stage's shape: admission's stage schema checks only name, family
      and dependencies, so a config of `42` or datasets of `:raw` are
      admitted, and resolution would throw merging into or mapping over
      them. A config that is not nil or a map, or datasets that are not
      nil or sequential, return a failure whose `:bind/malformed` is
      `:plan`. Their text is in a new system-locale catalog.
   2. Only after the check does it interpolate `${VAR}` placeholders in the
      environment, so credentials resolve on the worker and never enter the
      admitted plan or its hash.
   3. It resolves every `:plan/stages` entry with `resolve-stage-refs`
      against the worker's context, using stage configs from the
      interpolated environment.
   4. The pipeline is `:plan/pipeline` with `:pipeline/id` set to the
      plan's run id and the resolved stages. Nothing is minted, so binding
      the same plan twice gives the same ids, dependencies and stage data.
      Built-in quality rules are rebuilt on each bind with new check fns,
      so two bindings are equal only without them.
3. `env/read-env-config` reads an environment file as written, without
   interpolation. `load-env-config` is now `read-env-config` followed by
   `resolve-env-vars`, with the same results and failures as before.
4. The interface exports `bind-plan` and `read-env-config`. The interface
   had no `:stratum` metadata, so editing it arms the stratum autofix on
   the whole file; that autofix is its own commit with no behavior change.
5. `pipeline-config` depends on `content-hash` and on `pipeline-plan`,
   for `plain-value?`; its tests take the fixture plan from `admit`.
   `pipeline-plan` does not depend on `pipeline-config`, and every
   project with `pipeline-config` already has `pipeline-plan`.
6. A built-in quality rule keeps the descriptor's `:rule/severity`. The
   rule-registry constructors took only their fields, so a declared
   `:warning` became `:error` (or a declared `:error` on a pattern rule
   became `:warning`), and records that should only have been warned
   about were filtered out. `guarded-constructor` now sets the declared
   severity on the built rule; without one, the constructor's default
   stays. A declared severity other than `:error` or `:warning` (the
   string `"error"`, `:info`) makes the descriptor invalid: it stays data
   with a `:rule/error` and no check fn, so preflight refuses it as
   `:quality-rule/invalid` rather than letting a rule data-quality does
   not filter on pass records through.
7. A type-check for a type data-quality does not check (`:date`,
   `:instant`) is invalid the same way. data-quality builds such a rule
   with a check that passes every value, so an environment-only pack that
   now hydrates would have skipped its declared validation. data-quality's
   type `case` becomes `type-predicates`, and its interface exports
   `checked-types`, so the list of checked types lives in one place. The
   edit armed stratum-lint's autofix on `rules.clj`, which had no layer
   headings: it added them and `:stratum` metadata, and moved
   `type-check-rule` below `type-predicates`. No rule changes behavior.
   A range rule is invalid the same way unless `:rule/min` and
   `:rule/max` are numbers with min no greater than max. Without numeric
   bounds data-quality builds a rule whose check throws on the first
   numeric value, after earlier stages have run.
8. `resolve-quality-pack` hydrates only a map pack whose `:pack/rules` is
   sequential, the shape preflight accepts, and returns any other pack as
   it is. Hydration threw on a pack that is not a map or whose rules are a
   scalar, turned a map of rules into its entries, and turned a set into
   a vector, which then passed preflight's sequential check. Preflight
   now sees the pack as written and refuses it as `:quality-pack/empty`
   or `:quality-pack/malformed`. Environment-only packs now reach
   hydration, so this also keeps a malformed one from throwing out of
   `bind-plan` or `resolve-pipeline`. Within a pack, a rule entry that is
   not a map is left as given: `lookup-rule` map-destructures its
   argument, so an odd-length list threw and an even-length list hydrated
   into a rule preflight accepted. Preflight refuses such an entry as
   `:quality-rule/unresolved`.

Not in this PR: a caller that binds a decoded plan and runs it. The ETL
runner keeps its `resolve-pipeline` path.

## Testing Plan

1. `plan-binding-test`, with a plan from `pipeline-plan/admit`:
   1. The bound pipeline passes `validate-pipeline`, carries the plan's run
      id, stage ids and dependencies, and equals a second binding (its
      custom rule is the registry's own instance). With a built-in rule,
      two bindings agree without check fns, and the check fn is new each
      time.
   2. The connector ref, both stages' datasets and a custom quality rule
      resolve against the worker's context, and the environment's
      `${PATH}` placeholder is interpolated in the stage config.
   3. An environment interpolated before binding, a missing environment,
      and changed or missing inputs are each refused as `:invalid-input`,
      naming the field.
   4. Inputs of `#{1 1.0}` against an admitted `#{1.0}` (same hash), inputs
      with an Instant and a Date for one moment in a set (hashing throws),
      inputs holding `#{[z 3384305661] [a/b 689403205] [true 2737266358]}`
      (ordered by insertion), and an environment holding an atom are each
      refused as
      `:invalid-input` with `:bind/not-plain-data` naming the field. The
      admitted `#{1.0}` itself binds.
   5. An admitted environment whose `:env/stages` maps a stage to `42`,
      or is a vector or a set of names, supplied unchanged, is refused
      with `:bind/malformed` `:environment` instead of throwing.
   6. An admitted stage whose config is `42` or `"flat"`, or whose input
      or output datasets are `:ds/raw` or `7`, is refused with
      `:bind/malformed` `:plan` instead of throwing.
   7. A plan admitted with `*print-namespace-maps*` true binds with it
      false, and the reverse. The request's environment, `{:env/stages
      ...}`, prints as `#:env{...}` only when it is true; without #2757's
      pin in content-hash both cases fail as `:bind/mismatch`.
2. `resolver-test`: a quality pack supplied only by the environment
   hydrates. Built-in rules keep a declared severity (`:warning` on a
   required rule, `:error` on a pattern rule) and otherwise get the
   constructor's default. A severity of `"error"`, `:info` or `false`
   leaves the rule invalid, with no check fn, and so does a `:date`
   type-check, declared or supplied only by the environment; a `:string`
   type-check still hydrates. A range rule with no bounds (supplied only
   by the environment), no max, string bounds or min above max is invalid
   too; a range of 0 to 9 hydrates and passes 5. `env-test`: `read-env-config` keeps a
   placeholder that `load-env-config` resolves.
3. The existing `pipeline-config` tests and the ETL base tests pass.
4. Mutation checks: no hash check, inputs unchecked, hashing after
   interpolation, no interpolation, a reader that interpolates, refs left
   unresolved, the old rule-resolution order, freshly minted stage ids, a
   `:fault` anomaly, a dropped severity, an unchecked severity, an
   unchecked type-check type, unchecked range bounds, an unchecked
   environment or stage shape and unchecked supplied values each fail a test.
5. `resolver-test`: an environment-only pack that is not a map, whose
   `:pack/rules` is a map, a set or a number, or whose rule entries are
   lists of odd and even length, a vector and a string, comes back from
   resolution as given, for preflight to refuse as `:quality-pack/empty` or
   `:quality-pack/malformed`. Hydrating them fails the test.

## Deployment Plan

None. Nothing calls `bind-plan` or `read-env-config` yet. Pipelines
resolved with `resolve-pipeline` change only when an environment supplies
a quality pack for a stage that declares no config; those rules now
resolve. A built-in rule that declares a severity now has that severity,
in declared and environment-supplied packs alike; one that declares a
severity other than `:error` or `:warning`, a type-check for a type
data-quality does not check, or a range rule without numeric bounds
(min no greater than max), fails preflight. Before, such a type-check
in a declared pack hydrated and passed every value. A malformed pack,
declared or from the environment, now fails preflight by name instead of
throwing during resolution. A pack whose rules are a set now fails
preflight as `:quality-pack/malformed`; before, hydration turned the set
into a vector and it passed. No pack in this repo uses a set.

## Related Issues/PRs

Part of #2435 (tracker #2421). Layer: application, below the worker that
will call it. Builds on the A3 admission PR #2744 (merged), whose plan it
binds; #2751 runs the bound stages.

## Checklist

- [x] An admitted plan binds to the worker's refs, rules and environment.
- [x] The plan's ids carry through; binding mints nothing.
- [x] An environment or inputs other than the admitted ones are refused.
- [x] Placeholders resolve on the worker, after the hash check.
- [x] A worker can read its environment as written.
