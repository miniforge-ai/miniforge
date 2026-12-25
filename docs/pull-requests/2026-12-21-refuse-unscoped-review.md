<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): refuse a reviewing run that declares no review scope

## Overview

The reviewer refuses a task that declares no scope: `effective-review-scope`
throws, because reviewing every file reintroduces the scope creep the declared
scope exists to stop. A spec's `:spec/intent :scope` is optional in the spec
schema, so a run without one started, ran every phase before review, and then
failed at review. This change refuses such a run when the runner admits it,
before any phase runs.

## Motivation

A run whose workflow has a review phase cannot pass without a review scope.
Finding that out after plan, implement and verify spends every agent call
those phases make. The `:simple` workflow is about to gain a review phase, so
every `:simple` run without a scope would hit this too; canonical-sdlc's
non-DAG runs already do.

## Changes in detail

- `agent/reviewer/scope.clj`: `declared-scope` is public, and the agent
  interface exports it as `declared-review-scope`. It is the rule
  `effective-review-scope` applies: `:task/scope`, then `:task/files-in-scope`,
  then the intent's `:scope`, the first with a non-blank path.
- `phase-software-factory/review_task.clj`: `unscoped-input-refusal` returns an
  `:invalid-input` anomaly when a run's input declares no review scope. It reads
  the two input keys `build-review-task` passes to the reviewer, `:intent` and
  `:files-in-scope`. The message (`:review/scope-missing`) says to add the paths
  the work may change as `:scope` under `:spec/intent`.
- `phase-software-factory/review.clj`: the review interceptor declares that
  check as `:refuse-input`.
- `workflow/runner_preparation.clj`: `input-refusal` returns the anomaly of the
  first pipeline phase whose `:refuse-input` refuses a fresh run's admitted
  input. A resume is not checked, as with the other admission refusals: a
  refusal would be persisted over the run's checkpoint.
- `workflow/runner_session.clj`: the session checks `input-refusal` before it
  builds the initial context. A refusal becomes a failed context the same way
  the other admission anomalies do, so the run ends `:failed` with the
  refusal's message and no phase entered.

The interceptor key keeps phase knowledge out of the engine: the runner asks
each phase, and only the review phase knows what a review needs.

### Behavior changes to note

- A fresh run of any workflow with a review phase is refused when its input
  has no `:scope` under `:intent` and no `:files-in-scope`. This includes a
  canonical-sdlc run whose DAG tasks would each have taken planned files as
  their scope. Such a run could only finish when every task had planned files
  and the run's own review was skipped after its tasks opened pull requests;
  otherwise it failed at review. Every runnable spec under `work/` declares a
  scope; the one that does not is a parking-lot document.
- A DAG task's sub-run is admitted on its planned files or, with none, on the
  spec's scope, as review already resolved them.
- A resumed run is not refused. One without a scope still fails at review, as
  before.

## Testing plan

- `review-input-refusal-test`: unscoped input is refused with the message;
  a spec scope or planned files are admitted; the registered review
  interceptor declares the check.
- `input-refusal-test`: the first refusing phase gives the anomaly; a resume
  is not checked; a refused run ends `:failed` with the message and enters no
  phase; an admitted run enters it.
- `scope-test`: `declared-scope` is nil exactly for the tasks
  `effective-review-scope` refuses, and leaves out changed paths.
- The workflow, phase-software-factory and agent test suites pass.

## Deployment plan

No migration. A spec without `:spec/intent :scope` needs one before it runs
under a workflow that reviews.

## Related work

Precedes the change that adds review to the `:simple` workflow, which raised
this case.

## Checklist

- [x] No commented-out tests
- [x] New behavior has tests
- [x] Docs updated (this document)
- [x] Focused PR
