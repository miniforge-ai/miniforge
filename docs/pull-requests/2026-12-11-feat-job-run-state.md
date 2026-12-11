<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-run): the run state model of a hosted job

## Overview

Run state PR for issue #2508, the hosted job API through which a consuming application runs published miniforge
workflows. The contract (#2761, #2762) and the identity ports (#2754, #2755) are on `main`. This PR adds the
`job-run` component: a pure, data-driven state model for one job's run. It confirms the job record's state values
that the ADR listed as provisional.

API surface class 1: internal EDN, reached only through the opt-in `job-service` project.

## Layer

Domain. Pure functions over EDN values: no I/O, store, service or HTTP. Base branch: `main`.

## Motivation

Miniforge owns the run lifecycle. Before a store, a service or a runner can record a run, the states a run takes,
the moves between them and the rules that hold across them need one definition that every later PR shares. The ADR
held the state values open until that definition existed.

## Changes in Detail

1. `job-run/resources/config/job-run/model.edn`: one `fsm` machine per dimension (execution, environment, domain,
   delivery) and one for controls, plus nine invariants across them. An event is named by the state it enters.
2. `job-run` namespaces:
   1. `schema`: the model's schema, the admission `{:run/id :run/workflow :run/created-at :run/policy-revision}`,
      the run `admit` makes and `transition` keeps, and the event `{:event/dimension :event/to :event/at ...}`.
   2. `model`: reads the bundled model and checks it against its schema and against `job-contract`'s run states.
      A model that fails either check is a `:fault` anomaly, which `admit` and `transition` return.
   3. `invariant`: reads one invariant against a run.
   4. `transition`: `admit` and `transition`. A refused event leaves the run as it was.
   5. `refusal`: anomalies whose messages come from the component's catalog.
   6. `interface`: `admit` and `transition`, each checking its inputs first: the admission; the run, then the
      event.
3. `job-contract`:
   1. `run-states`: each dimension's state values, gathered from the record's existing sets.
   2. `decisions`, `Decision` and `decision-kind?`. `ControlPayload` builds its decision enum from `decisions`.
   3. Re-exports for the run model: `WorkflowRef`, `Timestamp`, `Sha256Hex`, `ControlKind` and `Decision`.
4. Wiring: `job-run` and `fsm` join the `job-service` project, its `workspace.edn` entry and the root `:dev` and
   `:test` aliases. The opt-in profile test lists `job-run` as an opt-in brick.
5. ADR `docs/architecture/job-service-api.md`: the state values move from the provisional list to Decision item
   12, which names the run model. The section is renamed "Open items"; one item is left.

## Design Notes

1. All five value sets are confirmed unchanged, so `job-contract`'s `Job` schema and its tests keep their values.
   1. Execution: `admitted`, `running`, then one of `completed`, `failed` or `cancelled`. A run can fail or be
      cancelled before it starts.
   2. Environment: `none`, `acquiring`, `ready`, `releasing`, `released`, `uncertain`. These follow the
      `agent-environment` lease: provisioning, provisioned, releasing, released and cleanup-uncertain. An
      acquisition that fails with nothing made goes straight to `released`; one with an unknown outcome goes to
      `uncertain`, and `uncertain` can retry `releasing`.
   3. Domain: `none`, `candidate`, `validated`, `accepted`, `published`, `rejected`. `rejected` is reachable from
      `candidate` and `validated`, never from `accepted`.
   4. Delivery: `none`, `pending`, `delivered`, `failed`. `failed` can retry `pending`.
   5. Control: `queued`, `applied`, `verified`, `refused`.
2. The machines use the `fsm` component, as the task and heuristic lifecycles do, so this PR adds no state machine
   code of its own. Each machine's states must equal the contract's values for its dimension; the model does not
   load otherwise, so the two cannot drift apart.
3. Invariants are data: whenever a run matches `:if`, it matches `:then`. A condition names, per dimension, the
   states allowed; under `:entered`, per dimension, states it must have entered at some point; or a control
   pattern (kind, optional decision, states) that some control must match. Every state, kind and decision a
   condition names must be one the contract lists, so a typo makes the model a `:fault` instead of silently
   disabling the invariant.
   1. `acquisition-holds-admission`: a started or finished run's environment is not `acquiring`.
   2. `candidate-needs-a-started-run`: a candidate needs a run that entered `running`. A run can fail or be
      cancelled straight from `admitted`, so the current execution state cannot show a start; the instance's
      record of entered states can. `:entered` keeps the rule in the condition language over machine instances.
      A positive `:run/attempt` would also show a start, but it is a counter outside that language, and its
      meaning changes once retries arrive.
   3. `judgment-needs-a-completed-run`: validating, accepting and publishing a candidate need a completed run.
      Only `running` leads to `completed`, so this rule has no pre-start gap.
   4. `acceptance-needs-an-approval`: an accepted or published candidate has an approving acceptance decision.
      Worker output alone never accepts.
   5. `delivery-needs-acceptance` and `publication-needs-delivery`.
   6. `applied-cancel-means-cancelled`, `applied-approval-means-accepted` and `applied-rejection-means-rejected`:
      a control counts as applied only once its effect shows in the run.
4. Two orders are edges, not invariants. `candidate` has no edge to `accepted`, so accepting needs `validated`.
   `queued` has no edge to `verified`, so verifying a control needs `applied`.
5. A run holds one instance per dimension and one per control, keyed by control id. Queueing fixes a control's kind
   and, for the approval and acceptance decisions, its decision. `Run` requires that decision exactly for those
   kinds, so a stored control cannot lose its decision and slip past the effect invariants. Each instance keeps the
   first time it entered each state, for the projection; `Run` requires a control's queued time, which its status
   reports as requested.
6. Each recorded event raises `:run/revision` by one and chains `:run/history-hash`, the content hash of the
   previous hash and the event. Entering `running` counts an attempt; entering `candidate` stores the candidate
   hash. The hashes do not depend on the caller's `*print-namespace-maps*`: `content-hash` pins it since #2757,
   which this branch merges from `main`, so every caller gets one form. A local binding here would have given
   this component a second form.
7. Refusals: `:invalid-input` for an admission, run or event of the wrong shape, `:not-found` for a control the run
   lacks, `:conflict` for a missing transition (data `:from` and `:event`) or broken invariants (data
   `:invariants`).
8. The projection onto `job-contract`'s `Job` record is the next PR, stacked on this one. With it this PR measured
   about 700 reportable lines, over the 600-line PR budget; without it, 581 at open and 591 after the first Copilot
   round. Later rounds add the `Run` schema, its check at the interface and its decision and queued-time rules for
   controls, which take the PR to 642 reportable lines. The PR body carries `MINIFORGE_PR_BUDGET_OVERRIDE` with that
   reason.

## Not settled here

1. A run has one attempt: no edge leads back to `running`. Retries belong to the controls and recovery PR.
2. Event times are taken as given; the model does not check that they move forward.
3. Approval gates and input controls have no invariants yet. The controls and recovery PR adds them.
4. An event entering a value that is not a state of its dimension is a `:conflict`, the same as a missing
   transition, rather than `:invalid-input`.

## Testing Plan

1. `model_test`: the bundled model loads with one machine per contract dimension. A state the contract lacks, an
   event named apart from its target, an undeclared initial state and an invariant on an unknown dimension are
   each a `:fault`, as is a typo in a condition's states, its `:entered` states, a control pattern's states, its
   kind or its decision.
2. `transition_test`: every ordered pair of states in each machine, 129 pairs, is taken exactly when a hand-written
   table lists it, and a refusal names the state it left. Admission, runs and events are checked at the interface:
   a run missing its revision, in a state its dimension lacks, with a control that has no queued time, with an
   approval control that lost its decision, or with a cancel control that carries one, is invalid; the last two
   name the mismatch. A control the run lacks is not found; a control id cannot be queued twice; revision, attempt,
   candidate hash and history hash move as described; a model fault reaches the caller. The admission and a
   replayed history hash the same with `*print-namespace-maps*` bound true and bound false.
3. `invariant_test`: each of the nine invariants refuses the event that would break it and names itself, and the
   orders they ask for are taken: approval, delivery and publication; cancel after the execution is cancelled. A
   candidate is refused after admission, and after a run failed or was cancelled without starting.
4. `property_test`: 300 seeded walks of 80 random events each, allowed or not, from an admitted, a validated and an
   accepted run. No run reached breaks an invariant, checked by an oracle written apart from the model, nor
   accepts without validating or verifies without applying. The oracle reads a start from the entered states.
   The walks reach every state of every machine, and every run they reach is a valid `Run`.
5. Mutant checks, 26 of 26 caught, each run in its own JVM with the file restored byte-identical after:
   1. Removing any one of the nine invariants from `model.edn` fails `test-each-invariant-refuses-its-breach` and
      the walk test.
   2. Adding a `candidate` to `accepted` edge, or a `queued` to `verified` edge, fails `test-every-transition` and
      the walk test.
   3. Dropping the contract-states check or the machine shape check fails `test-a-broken-definition-is-a-fault`;
      dropping the decision check on queued controls fails `test-events-are-checked`.
   4. Restoring the old start check (execution past `admitted`), or making `:entered` always hold, fails
      `test-each-invariant-refuses-its-breach` and the walk test.
   5. Letting condition states, control-pattern states, kinds or decisions be any keyword fails
      `test-a-broken-definition-is-a-fault`.
   6. Removing the `*print-namespace-maps*` pin from `content-hash` fails `test-recorded-events`.
   7. Removing the run check from `interface/transition` (an error and a failure), or letting an instance's state be
      any keyword, fails `test-events-are-checked`. Letting `transition` lower `:run/attempt` fails the walk test,
      `test-recorded-events` and the invariant tests.
   8. Dropping the rule that a control carries a decision exactly for a decision kind, or the rule that it has a
      queued time, fails `test-events-are-checked`.
6. `job-run`: 11 tests and 198 assertions pass, with the `job-contract` tests, the new `decision-kind?` assertion
   among them. clj-kondo and stratum-lint are clean, and the stratum autofix leaves every file unchanged.

## Deployment Plan

Nothing deploys. The component is reached only through the opt-in `job-service` project.

## Related Issues/PRs

1. Issue #2508: authenticated durable job API for consuming applications.
2. #2761 and #2762: the job contract. #2754 and #2755: the identity ports.
3. Next: the projection onto the `Job` record, stacked on this branch.

## Checklist

- [x] Run model, invariants and confirmed state values, with tests
- [x] Gate 1 and gate 2 reviews before the first push
- [ ] CI green, Copilot threads resolved, squash-merged
