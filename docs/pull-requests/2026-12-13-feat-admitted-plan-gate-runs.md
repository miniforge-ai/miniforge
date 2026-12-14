<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test: run one admitted plan locally, through a backend and in a fresh JVM

## Layer

Test code: the ETL base's qualification scenarios, one project test, and its entry in the integration runner.

## Overview

The runs behind a `pipeline/admitted-plan` qualification gate for #2435. One pipeline is admitted once, then run
three ways:

1. with `execute-pipeline`, the synchronous local API;
2. through the recording backend over a local backend, which sends the plan across as JSON;
3. in a new JVM that gets only that JSON.

Each run returns one summary of plain data: run and stage ids, the graph, each stage's outcome, the quality
counts, the published records and the published file's SHA-256. The three summaries are expected to be equal.

## Motivation

The code for #2435 landed in #2744, #2751, #2764, #2810, #2815 and #2817. What is open is gate evidence: a
repeatable run tied to a build. This PR is the recording half. The probes for single-stage outcomes and refusals,
the criteria and the `gates.edn` entry follow, to keep each PR under the 600-line budget.

## Changes in Detail

In `bases/etl/test/ai/miniforge/etl/qualification/`:

1. `admitted-plan-fixtures`: the request and the source's records, as plain data. Issues and Users are independent
   branches. Issues spawns one Notes child per issue. Check waits for all of them and rejects the one record
   without a title. Publish writes a file.
2. `admitted-plan-registry`: the connectors, the spawn fn and the bind fn that every process uses. The connectors
   log each call. A credential is logged as resolved, unresolved or absent, never by value.
3. `admitted-plan-summary`: what one run did, in the shape all three share. Its graph comes from the stages that run
   was given: the bound pipeline's for the local API, the recorded JSON's for a backend.
4. `admitted-plan-runs`: the three runs.
5. `admitted-plan-worker`: the fresh JVM's `-main`. It decodes the JSON, admits the same request again, runs the
   decoded plan on a local backend and writes an EDN report.
6. `files`: `workspace-root` and `with-temp-dir`, moved out of `preflight-runs` so both gates use them. The temp
   directory's name prefix is now `qualification-gate`.

Elsewhere:

1. `projects/data-foundry/test` is new and holds the fresh-JVM test. Starting that JVM is too slow for a brick test.
   The project's `:integration` alias adds the directory, and `project-test-roots` in `tasks/test_runner.clj` lists
   it, so `bb test:integration` and CI run it.

## Testing Plan

1. `admitted-plan-runs-test`, in this process. Each test took under 50 ms on a quiet machine; on a busy one the
   slowest took 212 ms:
   1. The local run records all six stages, the children by id in the parent's result and in the graph, the one
      rejected record, the published records, the file's hash, and the credential as unresolved.
   2. The recording backend gives the same summary. Submitting twice gives one execution, and each resource is
      extracted once.
   3. The worker's report, given only the JSON, holds the same plan, the same identity on admission and the same run.
2. `admitted-plan-fresh-jvm-integration-test`, in `projects/data-foundry`: another process ends normally, decodes
   the same plan and records the same run. The credential is resolved there and unresolved here. It took 12 s on a
   quiet machine and 54 s on a busy one; the limit is 180 s.
3. The preflight gate's tests still pass after the move to `files`.

## Deployment Plan

None. Test code only.

## Related Issues/PRs

Gate evidence for #2435 (tracker #2421). Follows #2815 and #2817.

## Checklist

- [x] The credential's value is never written to a summary or a report.
- [x] Every process uses the same stage registry.
- [x] The fresh-JVM test runs in CI through `bb test:integration`.
