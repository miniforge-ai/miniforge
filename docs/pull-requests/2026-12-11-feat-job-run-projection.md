<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-run): project a run onto the Job record

## Overview

Projection PR for issue #2508, the hosted job API through which a consuming application runs published miniforge
workflows. The run state PR (branch `feat/job-run-state`) adds the `job-run` component: the machines, invariants and
transitions of a job's run. This PR adds `job-run/job`, which turns a run into `job-contract`'s `Job` record, the body
of `GET /v1/jobs/{run_id}`.

API surface class 1: internal EDN. The record it builds is the class-3 contract's.

## Layer

Domain. A pure function over the run value. Base branch: `feat/job-run-state`. Once that PR merges, this one
targets `main`.

## Motivation

The run state PR keeps each machine instance's first entry time into each state. The `Job` record needs those as
timelines and statuses. Split from the run state PR to keep each under the 600-line PR budget.

## Changes in Detail

1. `job-run` `projection`: `job` builds the record from the run.
   1. Execution, environment, domain and delivery carry their states; execution adds the attempt, domain the
      candidate hash once there is one.
   2. Controls are listed by the time they were queued, ties broken by control id, each with its requested,
      applied and verified times.
   3. Cancellation follows the first cancel control, in queue order, that took effect; else the first still queued;
      else the last refused one. Its outcome is `applied` once that control is applied or verified, and `failed`
      when it was refused.
   4. Cleanup starts when the environment first enters `releasing`. It is applied and verified when the
      environment reaches `released`; its outcome is `uncertain` while the environment is.
   5. Pending approvals are an empty list. Approval gates come with the controls and recovery PR.
2. `interface`: exports `job`, which checks its run against `Run` first.
3. `schema`: `Run` also requires that every dimension and control instance has the time it entered its current
   state, with a catalog message. The run state PR already requires each control's queued time.
4. Tests: `projection_test`, and the property walks also check that every run they reach projects onto a `Job`.

## Design Notes

1. An acquisition with an unknown outcome reports cleanup as `{:outcome :uncertain}` with no request time: nothing
   asked for a release, but the environment's state is not known.
2. An acquisition that fails with nothing made goes straight to `released` and reports no cleanup.
3. A released environment counts as cleanup verified, since `released` is the confirmed end of the release.
4. Contract decision: `job` returns a `Job` or, for a run that is not a `Run`, an `:invalid-input` anomaly, as
   `transition` does. A public function returns an anomaly for bad input rather than throwing or projecting a
   malformed record (rule 005, exceptions as data). Nothing calls `job` yet, so no caller changes.
5. The projection reads times from `:entered-at`, so `Run` must guarantee the ones the `Job` record needs. A
   control's requested time comes from its queued time, which the run state PR requires. The current-state rule
   here keeps every instance's record of entered states consistent with its state.

## Testing Plan

1. `projection_test`: an admitted, a published and a cancelled run are each written as a `Job` by the contract's
   writer. An admitted run has initial states and no timelines; a published run carries its candidate hash and its
   approval control. The cancellation timeline keeps each time, reports `failed` for a refused cancel, and follows
   an applied cancel over an earlier one still queued. Cleanup after an uncertain release and a retry keeps the
   first request time.
2. Order among several controls, each case sent in an order that differs from both queue time and id order:
   1. Controls queued at different times are listed by queue time; two queued at the same time are listed by id.
   2. Of two cancels still queued, the first queued is followed; of two cancels both refused, the last queued.
   3. An applied cancel is followed over one queued earlier (the case above).
3. `job` and `transition` refuse a run whose dimension lacks the time it entered its current state, and `job`
   refuses a control with no times and an applied control without its queued time, each with `:invalid-input`;
   `transition` names the rule.
4. `property_test`: every run the seeded walks reach validates as a `Job`, and as a `Run` under the new rule.
5. Mutant checks, 9 of 9 caught, each in its own JVM with the file restored byte-identical after: preferring a
   still-queued cancel over an applied one, reporting a release time without a release request, dropping the
   `failed` outcome of a refused cancel, ordering controls by id alone, ordering them without the id tie-break,
   following the last queued cancel instead of the first, projecting without checking the run (a run missing its
   delivery dimension must be `:invalid-input`), dropping `Run`'s rule that a control has its queued time (an
   applied control without it must be `:invalid-input`, since its status needs `:requested-at`), and dropping the rule
   that an instance has the time it entered its current state (fails `test-events-are-checked` and
   `test-projections-are-job-records`).
6. `job-run`: 17 tests and 222 assertions pass. clj-kondo and stratum-lint are clean, and the stratum autofix
   leaves every file unchanged.

## Deployment Plan

Nothing deploys. The component is reached only through the opt-in `job-service` project.

## Related Issues/PRs

1. Issue #2508: authenticated durable job API for consuming applications.
2. Base: the run state PR, branch `feat/job-run-state`.

## Checklist

- [x] Projection onto the `Job` record, with tests
- [x] Gate 1 and gate 2 reviews before the first push
- [ ] CI green, Copilot threads resolved, squash-merged
