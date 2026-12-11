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
   1. Refuses, as `:invalid-input` anomalies, through `checks`: a
      value that is not plain data (a function, record, atom, Java
      collection, mutable number such as an `AtomicLong`, or a collection
      of a type EDN does not read, such as a sorted map: its comparator is
      a function, and a custom one can make the `assoc` of `:stage/id`
      replace another key) or whose EDN does not read back equal (a keyword with a
      space, a float, NaN) or does not encode to UTF-8 without loss (a lone
      UTF-16 surrogate, which UTF-8 writes as `?`, so `"k?"` and the
      surrogate would share run ids, stage ids and hashes), checked before
      the schema reads the request so that no sorted map's comparator runs;
      a request off the schema; a map with a collection as a key, which content
      hashing would print as given, so equal requests could hash apart; a
      number that equals another number written differently (`1N`, a
      BigInteger, `1.0M`, `1E+2M`, `-0.0` as a Double or a Float), for the
      same reason; a map whose keys, or a set whose elements, mix a ratio
      and a decimal at any depth, or hold equal numbers of different types
      (`1` and `1.0`, `1` and `1M`, `1/2` and `0.5`) at any depth (content
      hashing sorts them with `compare`, which throws between `1/3` and
      `0.4M` and finds `1` and `1.0` the same; either way it falls back to
      printed text, so `#{[1 :a] [1.0 "s"] [1 "t"]}` sorts in a cycle by
      insertion order and equal values can hash apart; the numbers are
      grouped by value, so the check is one pass however often a number
      repeats); a set whose vectors of one length mix kinds of value in one
      position, nil aside, at any depth (`compare` throws between `z` and
      `true` and falls back to printed text, which disagrees with symbols'
      namespace-first order, so `#{[z 1] [a/b 2] [true 3]}` sorts in a
      cycle; one kind per position is stricter than needed, since
      `#{[:a 1] [:b "s"]}` never compares 1 with "s", but holds without
      comparing members pairwise); two
      stages with one name; a dependency on no stage; and a dependency
      cycle, naming the stages it leaves unordered (read through
      dag-primitives' `ok?` and `unwrap-anomaly`, not the result map).
   2. With no prior plan, builds one: stages keep their declared data, gain
      a stable `:stage/id`, and list dependencies as stage ids.
   3. `:plan/hashes` hold content hashes of the pipeline, the environment
      as written and the inputs. The environment is not copied into the
      plan, so a credential in an env file cannot reach the wire.
   4. With a prior plan under the same key: a prior equal to the plan the
      request builds is returned unchanged; other hashes are a `:conflict`
      anomaly. A prior under another key, not a plan, or altered after
      admission (the same hashes with another stage config or run id) is
      `:invalid-input`. So is a prior equal to the plan whose request fails
      an admission check, such as a stage config of `10N` or an
      `AtomicLong` of 10 where the plan has `10`: such a prior is refused
      by encode, so admission does not return it.
   5. `rebuilds?`: a plan is determined by its request key, pipeline and
      hashes. This rebuilds the request a plan carries, runs every
      admission check on it, recomputes its pipeline hash, and requires the
      plan built from it to be equal. A plan with a changed stage config
      therefore fails here, not only at decode. The hash is computed only
      after the checks pass, since hashing throws on some values they
      refuse (an Instant and a Date for one moment in one set). The whole
      plan must also pass the request's value checks (`plain-plan?`):
      equality with the rebuilt plan misses a record of hashes, which
      equals itself but decodes as a map, and an `AtomicLong` version,
      which equals `1`. Admission runs the same check on a prior. Both
      run it before reading the plan at all, as encode does before the
      schema: a sorted map's comparator runs on every lookup and assoc,
      and one that throws would otherwise make encode or admit throw
      instead of refusing.
      Metadata is not checked: `=` and the hashes ignore it, encode drops
      it, and nothing reads it from a plan.
3. `wire`: JSON. Run and stage ids, names, families, dependencies and
   hashes are plain JSON fields an orchestrator outside the JVM can
   schedule by. The pipeline and each full stage are canonical EDN
   strings, read back with `clojure.edn`, which evaluates nothing. Encoding
   refuses a plan that does not rebuild, such as one holding an atom in a
   stage config. Decoding refuses unreadable text, a plan off the schema, a
   stage whose JSON fields disagree with its EDN, a pipeline that, rebuilt
   from the plan's info and stages, does not hash to
   `:plan/hashes :pipeline` (a changed stage config), and a plan that does
   not rebuild: ids that do not derive from the request key and stage
   names, a duplicate or self-dependent stage, or stages inside the
   pipeline info, even with the pipeline hash recomputed.
4. `source`: the pipeline as hashed (a stage's own `:stage/id` dropped,
   absent dependencies as none) and the same pipeline rebuilt from a plan.
5. Every refusal's data carries `:refusal/reason`, its message key.
   Messages come from the component's catalog.
6. Wiring: the component's paths in the root `:dev` and `:test` aliases and
   a dependency of the data-foundry project.

Hashes and wire EDN go through `content-hash/canonical-edn`; #2757 makes
its output independent of the caller's printer bindings.

Not in this PR: binding a plan to rule functions and connectors (A4; the
single-stage executor it feeds is #2751), spawn decisions as data (A5), the execution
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
   6. Numbers in their one spelling (`1`, a large `N` integer, `1.5M`,
      `100M`, `0.0`) are admitted, and the same request reuses the plan.
      Map keys mixing ratios or decimals with longs and doubles, but not a
      ratio with a decimal, are admitted, and the same entries in another
      order reuse the plan; so are values mixing a ratio and a decimal,
      and a set of vectors mixing unequal longs and doubles. Sets whose
      vectors hold one kind per position are admitted, with nil, maps and
      nested vectors in a position.
      A request key with a surrogate pair is admitted, with a run id apart
      from `"k?"`.
   7. Forty-one invalid requests or priors each give their own reason,
      including collection map keys in inputs and in a stage config,
      numbers spelled apart in inputs (also with a prior under the same
      key), the environment and a stage config (Float negative zero among
      them), a lone surrogate in the request key and in a stage name, an
      `AtomicLong` in a stage config, a stage written as a sorted map, a
      stage config sorted by a custom comparator, input keys mixing `1/3`
      and `0.4M`, a set of `[1/3]` and `[0.4M]` in a stage config, sets
      of vectors mixing `1` with `1.0` and with `1M` in inputs, sets of
      vectors and of nested vectors mixing symbols and `true` in one
      position, a
      pipeline sorted by a comparator that throws once the map is built,
      and a prior altered after
      admission (another stage config, another run id, an equal `10N` or
      `AtomicLong` in place of `10`, hashes as a record, a version of
      `1N` or an `AtomicLong`, pipeline info sorted by a comparator that
      throws on `:pipeline/stages`).
   8. A first stage depending on the last is refused naming every stage
      the cycle leaves unordered: `Check, Ingest A, Join`.
2. `wire-test`: a plan round-trips through JSON unchanged, including one
   whose stage config holds a set of vectors, maps and sets (content
   hashing canonicalizes set members before sorting them, so maps and sets
   compare by their sorted text). A sampled check over 3,301 canonical
   collections found 455 of 60,000 random sets whose order depended on
   insertion, every one of them refused by `unordered-numbers?`, and none
   among the sets admission accepts. A second, over sets of vectors mixing
   symbols, booleans, nil, numbers, keywords, strings, characters, maps,
   sets and vectors, found 91 of 60,000 whose order depended on
   insertion, every one refused by `mixed-columns?`; ids, names,
   families and dependencies are plain JSON; thirteen bad texts (not JSON,
   an EDN `#=` eval form, an unknown tag, a later version, a malformed
   hash, two disagreeing fields, a changed request key, a changed stage
   config, changed pipeline info, and three forged plans with a recomputed
   pipeline hash: a self-dependent stage, a duplicate stage, stages inside
   the pipeline info) each give their reason; encoding refuses a non-plan,
   a plan holding an atom or an `AtomicLong`, a plan whose hashes are a
   record or whose version is an `AtomicLong`, a plan whose stage config
   is a sorted map, a plan whose pipeline info is sorted by a comparator
   that throws, a plan with a foreign run
   id, and a plan whose
   stage config changed after admission, and a plan whose stage config
   holds an Instant and a Date for one moment (`:wire/not-admitted`, not
   an exception).
3. Mutation checks: disabling the rebuild check, the field agreement
   check, the plain-data (or its collection-class part), read-back,
   UTF-8, collection-key, number-spelling, mixed-number, equal-numbers or
   mixed-kind
   check, hashing before the checks in `rebuilds?`, skipping the
   admission checks on a prior's request, the whole-plan value check or
   its number-spelling part, running that check after the plan or request is read, copying the
   pipeline hash into the rebuilt plan, the prior checks (including
   the comparison with the rebuilt plan), the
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
