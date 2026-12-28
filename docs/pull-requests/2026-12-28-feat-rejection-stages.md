<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: a rejected record lists its rules by stage

## Layer

1. `connector`: a protocol for a sink that writes a whole output each time.
2. `pipeline`: with a record id, each validate stage needs a name that no other validate stage has.
3. `pipeline-runner`: what a run's record outcome says of a rejection, and the same name check for a spawned
   stage.

## Overview

A run that declares a record id says what became of each record. This PR adds to a rejected record's outcome
which validate stage rejected it, with that stage's rules. A later run can then tell which stage has to judge
the record again. The rules that use this follow in the next PR.

## Motivation

Sixth part of #2423, which asks for a recovery that retries only unresolved deliveries. A recovery must keep a
record rejected until the stage that rejected it has judged it again. For that, the outcome has to name the
stage. This PR was split from #3023, with the recovery rules, to keep each under the PR size limit.

## Changes in Detail

1. `record-outcomes`:
   1. A rejected outcome lists its rules by the name of the validate stage that ran them, under `:rule/stages`:
      `{"Check" [:rule/id ...]}`. A stage is known by name, as its id may change from run to run. `:rule/ids`
      stays as it is.
   2. `outcomes?` says whether a value, which may come from a file, is a list of outcomes with no record twice.
      A rejection in it must list its rules as a run leaves them: under `:rule/ids`, and by stage under
      `:rule/stages`, where each stage has at least one rule and the stages have between them the rules of
      `:rule/ids`, each as often. A record that was not rejected has neither list. Nothing calls it yet: the
      recovery rules do, to refuse a damaged file.
2. Stage names. A rejection is now listed by a validate stage's name, so that name has to stand for one stage,
   as a publish stage's does for deliveries.
   1. `pipeline/validate-pipeline` refuses a pipeline with a record id in which two validate stages share a
      name.
   2. A stage whose spawn function returns a validate stage with a name that another validate stage has fails,
      as it does for a publish stage. The scheduler gives it the names of both families under
      `:pipeline/stage-names`, which replaces `:pipeline/publish-names`.
   3. A publish stage and a validate stage may still share a name.
3. `connector`: the protocol `WholeOutputSink`, with `whole-output?`, for a sink that writes its whole output
   whatever the publish mode. The pipeline-output connector has it. Nothing calls it yet: the recovery rules
   do, since such a sink must be given every record again.

## Testing Plan

1. `record-outcomes-test`: a rejected outcome lists the rule under its stage. A stage that spawns a validate
   stage named as another fails; one that spawns a publish stage with a validate stage's name does not.
   `outcomes?` refuses sixteen kinds of damage, among them a record twice, a rejection that names no stage or
   no rule, a stage with no rule or with another rule than `:rule/ids` has, and rules on a record that was
   not rejected. It accepts the outcomes of a run with a rejected record.
2. `record-id-test`: two validate stages with one name are refused when the pipeline has a record id. Two
   names, no record id, or a publish stage with the name are not.
3. The pipeline-output connector's tests check that it has the protocol.
4. I broke the name checks, the outcome's stage list and `outcomes?` in turn, seventeen ways. Each time one
   of these tests failed.

## Deployment Plan

Two changes show in a run, both only for a pipeline that declares `:pipeline/record-id`:

1. A rejected outcome has `:rule/stages`.
2. A pipeline in which two validate stages share a name is refused. The one pipeline in this repository that
   declares a record id, `fred-risk-data`, has one validate stage.

## Related Issues/PRs

Part of #2423 (tracker #2421). The recovery rules follow, then #3023 with the runner and #3024 with the
command's `--recover` option.

## Checklist

- [x] A run without a record id is unchanged.
- [x] Each new check has a test that fails when the check is broken.
- [x] `whole-output?` and `outcomes?` have their callers in the next PR, named above.
