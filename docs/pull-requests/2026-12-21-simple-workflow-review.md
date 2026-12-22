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

- `workflows/simple.edn` and `workflows/simple-v2.0.0.edn`: add
  `{:phase :review :on-fail :implement}` after verify, and name review in the
  description. The entry takes the registry defaults: the reviewer agent and
  the review-approved, quality-check and policy-review gates.
- `simple-workflow-definition-test`:
  - both copies list plan, implement, verify, review and done; review
    returns to implement and keeps the registry's gates
  - after a verified run, review runs next; requested changes return to
    implement, and an approval finishes the run
  - a DAG task's sub-workflow under `:simple` runs implement, verify, review
    and done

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
- `miniforge resume` loads the workflow definition again by its id and
  version, so a `:simple` run resumed after this change runs review before
  done. The version stays 2.0.0, as when verify was added.

## Testing plan

- `simple-workflow-definition-test` passes, and its phase-list, review and
  DAG-task tests fail with the review entries removed.
- The workflow component's full test suite passes.

## Deployment plan

No migration. A resumed run reads the current definition (see above).

## Related work

Follows the change that lands a DAG run's combined task output in the run's
checkout before verify; without it, the run's review after a DAG would read a
checkout without the tasks' changes. Also follows the change that refuses a
reviewing run with no declared review scope at admission; without it, an
unscoped `:simple` spec would run plan, implement and verify and then fail
in review.

## Checklist

- [x] No commented-out tests
- [x] New behavior has tests
- [x] Docs updated (workflow descriptions)
- [x] Focused PR
