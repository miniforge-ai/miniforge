<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): the simple workflow reviews its change before done

## Overview

The `:simple` workflow ran plan, implement and verify, then finished. A run
passed once its gates and tests passed; nothing read the change against its
spec. This change adds canonical-sdlc's review phase between verify and done,
with the same `:on-fail :implement`.

## Motivation

Passing tests show that the code loads and that its own tests agree with it.
They do not show that the change does what the spec asks, or that it follows
the repository's standards. Runs under `:simple` passed with output that
missed acceptance criteria. Canonical-sdlc catches that in review; `:simple`
had no step that could.

## Changes in detail

- `workflows/simple.edn` and a new `workflows/simple-v2.1.0.edn`: add
  `{:phase :review :on-fail :implement}` after verify, name review in the
  description, and set the version to 2.1.0. The entry takes the registry
  defaults: the reviewer agent and the review-approved, quality-check and
  policy-review gates.
- `workflows/simple-v2.0.0.edn` is unchanged, so a run recorded under 2.0.0
  resumes on the pipeline it started with (see below).
- `workflows/README.md`: the catalog lists 2.1.0.
- `simple-workflow-definition-test`:
  - both copies list plan, implement, verify, review and done; review
    returns to implement and keeps the registry's gates
  - after a verified run, review runs next; requested changes return to
    implement, and an approval finishes the run
  - a DAG task's sub-workflow under `:simple` runs implement, verify, review
    and done
  - a run that names no version loads 2.1.0
  - a run recorded under 2.0.0 loads the 2.0.0 pipeline, which continues
    the machine state it saved after verify; under 2.1.0 no phase matches
    that state

### Behavior changes to note

- Every `:simple` run now makes at least one reviewer call, and a review that
  requests changes sends the run back to implement. Those redirects count
  toward the run's redirect limit, and review's own convergence caps apply.
- A DAG task under `:simple` is reviewed before its branch merges, because
  the task's sub-workflow keeps every pipeline phase except explore, plan and
  observe.
- After a DAG, the run's own review runs after its verify. With the change
  this follows, both read the combined task output in the run's checkout.
  `:simple` has no release phase, so its tasks open no pull requests and
  review's `:skip-after-dag?` (canonical-sdlc's flag) would never apply. A
  DAG run under `:simple` therefore makes one review per task and one for
  the combined output.
- A `:simple` spec that declares no review scope (no `:spec/intent :scope`)
  is now refused when the run starts, before plan, with the reviewer's
  scope-missing message. Before this change `:simple` had no review and ran
  such a spec. The refusal is the review phase's own admission check, which
  already applies to every workflow with a review phase. The parent run is
  the one checked, so an unscoped spec never reaches its DAG; a DAG task's
  planned files count as its scope.
- `miniforge resume` loads the workflow at the version the run recorded. A
  `:simple` run started before this change recorded 2.0.0, so it resumes and
  finishes without review. A checkpoint names the machine state by the
  phase's position in the pipeline, and review takes done's position, so a
  2.0.0 run saved after verify could not continue under the new pipeline.
- `:simple-v2`, which loads the highest `simple-v2.*` file whatever version
  it names, now loads 2.1.0. No spec in `work/` names it.

## Testing plan

- `simple-workflow-definition-test` passes, and its phase-list, review and
  DAG-task tests fail with the review entries removed.
- The resume test fails if `simple-v2.0.0.edn` gains the review entry.
- The workflow component's full test suite passes.

## Deployment plan

No migration. New runs use 2.1.0; runs recorded under 2.0.0 resume on 2.0.0
(see above).

## Related work

Follows the change that lands a DAG run's combined task output in the run's
checkout before verify; without it, the run's review after a DAG would read a
checkout without the tasks' changes. Also follows the change that refuses a
reviewing run with no declared review scope at admission; without it, an
unscoped `:simple` spec would run plan, implement and verify and then fail
in review. Builds on #3232, which resumes a run started on "latest" on the
version its snapshot recorded; without it, a 2.0.0 run started on "latest"
would resume on 2.1.0 and fail with `:missing-current-phase`.

## Checklist

- [x] No commented-out tests
- [x] New behavior has tests
- [x] Docs updated (workflow descriptions)
- [x] Focused PR
