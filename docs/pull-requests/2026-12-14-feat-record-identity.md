<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: a pipeline declares the fields that identify its records

## Layer

1. `data-quality`: which records a set of rules keeps out.
2. `pipeline`: the optional `:pipeline/record-id` field.
3. `pipeline-runner`: record ids on every stage.

## Overview

A pipeline can now declare the field, or fields, that identify a record. Validate and publish stages then name each
record by those values, and a stage whose records cannot be named fails.

## Motivation

Second part of #2423. Nothing tied a record in one stage to the same record in the next. A sink's receipt named a
position, and a rejected record was only a number in a count.

## Behavior changes

Only a pipeline that declares `:pipeline/record-id` changes:

1. A stage that produces a record without a value in a declared field fails.
2. A validate or publish stage given two records with one id fails before its rules or its sink see any record.
3. Its sink gets the declared ids under `:publish/record-ids`, not positions. The values of several fields are joined
   with `/`. A `/` or `%` inside one is escaped, so two records with different values never share an id.

Every validate stage's run also gains `:quality/rejections`, by position when no id is declared.

## Changes in Detail

1. `data-quality`: `rejections` returns the index of each record `filter-passed` leaves out, with the rules that keep
   it out.
2. `pipeline`: `validate-pipeline` accepts a keyword or a non-empty vector of keywords as `:pipeline/record-id`. It
   absorbs its one-caller helper, which brings the namespace to three layers.
3. `pipeline-runner`:
   1. `record-identity`: the ids, and the failure of a stage whose records cannot be named.
   2. `stage-dispatch`: choosing the executor for a family, moved out of `stage-exec`, with the identity checks
      around it.
   3. `run` passes the declaration to each stage.
4. `docs/user-guide/pipeline-stages.md` describes the declaration.

## Testing Plan

1. `record-identity-test`, through `execute-stage`: ids from one field, from two and by position, and values that hold
   the separator. Missing, blank and repeated ids fail the stage with nothing published. Rejected records are listed
   by id.
2. `record-identity-test`, through `execute-pipeline`: the pipeline's record id reaches its stages, so a rejection and
   the sink use the declared ids, and an ingested record without one stops the run before anything is published.
3. `rule-errors-test` covers `rejections`, and `record-id-test` in `pipeline` covers the new field.

## Deployment Plan

No migration. Existing pipelines declare no record id and run as before.

## Related Issues/PRs

Part of #2423 (tracker #2421), on top of the sink receipts PR. One outcome per record on the finished run comes next,
then the publication policy, the rejection artifact and recovery.

## Checklist

- [x] Two records with one id are never published as if they were one.
- [x] A record without an id stops the run at the stage that produced it.
- [x] A pipeline without a declaration behaves as before.
