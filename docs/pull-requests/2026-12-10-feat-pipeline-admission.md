<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(pipeline-plan): admit a pipeline request as a stable, serializable plan

## Overview

A new `pipeline-plan` component. `admit` turns a logical request (a
caller's key, the pipeline, the environment as written, and inputs) into an
admitted plan: a versioned value with stable run and stage ids, holding
data only. `encode` and `decode` carry the plan as JSON. This is the first
piece (A3) of #2435.

## Motivation

`pipeline-config/resolve-pipeline` mints random stage and pipeline UUIDs
and timestamps, and binds rule functions in the same step. A run cannot be
resubmitted under the same identity, and the resolved pipeline cannot
cross a process boundary. #2435 asks for an admitted plan that is pure
data, keeps the same identity for the same request, rejects a conflicting
reuse, and survives JSON.

## Changes in Detail

1. `identity`: the run id is a name-based UUID of the request key; a stage
   id is a name-based UUID of the run id and the stage's name. The same
   request gives the same ids in any process.
2. `admit request prior`:
   1. Refuses, as `:invalid-input` anomalies: a request off the schema; a
      value that is not plain data (a function, record, atom or Java
      collection) or whose EDN does not read back equal (a keyword with a
      space, a float, NaN); two stages with one name; a dependency on no
      stage; and a dependency cycle.
   2. With no prior plan, builds one: stages keep their declared data, gain
      a stable `:stage/id`, and list dependencies as stage ids.
   3. `:plan/hashes` hold content hashes of the pipeline, the environment
      as written and the inputs. The environment is not copied into the
      plan, so a credential in an env file cannot reach the wire.
   4. With a prior plan under the same key, the same hashes return the prior
      unchanged; other hashes are a `:conflict` anomaly. A prior under
      another key, or not a plan, is `:invalid-input`.
3. `wire`: JSON. Run and stage ids, names, families, dependencies and
   hashes are plain JSON fields an orchestrator outside the JVM can
   schedule by. The pipeline and each full stage are canonical EDN
   strings, read back with `clojure.edn`, which evaluates nothing. Decoding
   refuses unreadable text, a plan off the schema, a stage whose JSON
   fields disagree with its EDN, ids that do not derive from the request
   key and stage names, and a pipeline that, rebuilt from the plan's info
   and stages, does not hash to `:plan/hashes :pipeline`. A changed stage
   config is caught there.
4. `source`: the pipeline as hashed (a stage's own `:stage/id` dropped,
   absent dependencies as none) and the same pipeline rebuilt from a plan.
5. Every refusal's data carries `:refusal/reason`, its message key.
   Messages come from the component's catalog.
6. Wiring: the component's paths in the root `:dev` and `:test` aliases and
   a dependency of the data-foundry project.

Not in this PR: binding a plan to rule functions and connectors and the
single-stage executor (A4), spawn decisions as data (A5), the execution
backend protocol and ETL runner selection (A6), and the fresh-JVM parity
gate (A7). Timeout and retry policy fields wait for the durable run store
(#2424).

## Testing Plan

1. `admit-test`:
   1. A pipeline with two joined branches and a quality check admits to a
      valid plan; a second admission gives the same plan; dependencies are
      the joined stages' ids.
   2. Another request key gives other run and stage ids.
   3. An environment holding a credential string: the plan does not contain
      it, and its hash differs from no environment.
   4. The matching prior comes back identical; a changed pipeline,
      environment or inputs under the same key is `:admit/conflict`.
   5. A stage with no dependencies key and the same stage with none listed
      hash alike, so the first plan is reused.
   6. Thirteen invalid requests or priors each give their own reason.
2. `wire-test`: a plan round-trips through JSON unchanged; ids, names,
   families and dependencies are plain JSON; ten bad texts (not JSON, an
   EDN `#=` eval form, an unknown tag, a later version, a malformed hash,
   two disagreeing fields, a changed request key, a changed stage config,
   changed pipeline info) each give their reason; encoding a non-plan is
   refused.
3. Mutation checks: disabling the id derivation check, the field agreement
   check, the plain-data or read-back check, the prior check, the
   duplicate, dependency or cycle check, the pipeline hash check, or using
   random stage ids each fails a test.

## Deployment Plan

None. A new component; nothing calls it yet.

## Related Issues/PRs

First piece of #2435 (tracker #2421). Builds on the #2422 preflight work.

## Checklist

- [x] The plan holds no function, connector, atom, process handle or
      environment value.
- [x] The same request gives the same ids; a conflicting reuse is refused.
- [x] The plan survives JSON; decoding evaluates no code.
