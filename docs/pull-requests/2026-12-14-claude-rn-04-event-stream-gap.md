<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# chore(work): cut rn-04 down to feeding SLI inputs from the event stream

## Overview

`work/rn-04-sli-slo-engine.spec.edn` asked for an SLI, SLO and error-budget
engine. `components/reliability` already is that engine: it computes the seven
N1 §5.5.2 SLIs, checks the §5.5.3 SLO targets, keeps rolling error budgets and
emits the N3 §3.17 reliability events. The meta loop runs it every cycle.

What the engine lacks is input. This PR rewrites rn-04 to cover only that gap:
feeding the meta loop's metrics store from each spec-driven run's event
stream, for the three SLIs whose observations the events already carry, once
each (SLI-1, SLI-4 and SLI-6).

## Motivation

Dogfood run 36 ran rn-04 and its planner answered "already satisfied" after
finding `components/reliability`. That was mostly true. One acceptance
criterion was not met: the SLIs are not computed from the event stream.

On main, the meta loop's `:metrics-store` is filled only by
`record-workflow-outcome!`. Only a spec-driven CLI run calls it:
`workflow_runner` `run-workflow-from-spec!`, once per finished run that was
not cancelled, with the run's status and a `nil` failure class. No phase,
gate, tool, context or failure entry is ever added, so the engine sees
observations for SLI-1 only.

The old spec also described work that is now wrong for this repository: a new
`reliability-metrics` component, an `observer` extension, and its own SLO
tables. An agent given it would rebuild a component that exists.

## Changes in Detail

### `work/rn-04-sli-slo-engine.spec.edn`

Rewritten to version 2.0.0 and brought into line with rule 021
(work-spec authoring): `:spec/intent` scope is a list of globs, and the spec
now has `:spec/priority` (tier `:medium`, theme `:reliability-taxonomy`) and
`:spec/workflow-type :simple`.

The description states what exists, what is missing, and the three feeds:

| SLI | Event | Store entry |
|---|---|---|
| SLI-1 | `:workflow/completed`, `:workflow/failed` | `:workflow-metrics` |
| SLI-6 | `:workflow/failed` with `:failure/class` | `:failure-events` |
| SLI-4 | first `:gate/passed` or `:gate/failed` per workflow id, phase and gate id | `:gate-metrics` |

`:workflow/cancelled` adds nothing, as N3 §3.21 requires.

SLI-4 counts a gate's first evaluation in each phase. `:lint` runs in both
implement and verify, so keying on workflow id and gate id alone would let an
implement pass hide a verify failure. Gate events do not name their phase, so
the subscription takes it from the latest `:workflow/phase-started` for the
same workflow id.

SLI-6 also needs a producer change. A spec-driven run's terminal
`:workflow/failed` event carries no `:failure/class` today, so the spec has
the CLI classify the run's failure with the failure-classifier interface and
pass the class.
`:failure/class` is an existing optional field of the event.

The scope lists the agent interface (`agent/interface.clj` and
`agent/interface/meta.clj`) next to `agent/meta/**`, because the CLI reaches
the meta loop only through that interface.

SLI-3 and SLI-7 are out of scope because no event carries their
observations yet. Each needs an N3 event change first.

SLI-5 is out of scope for another reason. The streaming callback already
publishes `:tool/call-completed`, which carries `:tool/success?` when the
provider reports the call's outcome, but N3 §3.5 specifies `tool/completed`,
and N3 appendix A.1 says one of the two tool-event vocabularies must be
withdrawn. Feeding SLI-5 from `:tool/call-completed` would make that choice
in passing, so it waits for N3.

SLI-2 is out of scope because its event is published twice. Each attempt of
a phase-software-factory phase (plan, implement, verify, review, release)
publishes `:workflow/phase-completed` from the phase's `:leave`, through
`emit-phase-completed!` in phase telemetry, and again from the workflow
runner's phase callback (`complete-phase!` in `runner_callbacks.clj`). Both
copies carry the same `:phase/duration-ms`, so counting every event would
count those attempts twice. Leaving one publisher is a separate change.

CLI runs that record no meta-loop outcome today are also out of scope: a
named workflow run (`run-workflow!`), `mf chain`, plan execution and the
resume command's DAG resume. The spec names them, so an agent does not read
"each run" as covering them.

The constraints keep the change small:

- The event-to-entry translation is a pure function of the subscription's
  state and an event; the state holds each workflow id's current phase and
  the gate evaluations already counted.
- Entries use the shapes `sli.clj` reads, with `java.util.Date` timestamps.
- The subscription replaces the runner's direct `record-workflow-outcome!`
  call, so each spec-driven run is counted once.
- The store is trimmed to the longest SLI window.
- `components/reliability` and the event schemas do not change.

The previous spec's `:feeds`, `:out-of-scope` and `:testing-strategy` keys are
gone. The spec parser keeps unknown top-level keys only in `:spec/raw-data`,
which no agent reads, so their content now lives in the description,
constraints and acceptance criteria.

### `work/rn-00-reliability-nines-dag.edn`

The rn-04 node's title, effort and components now match the cut spec: effort
`:S`, extending `:agent`. The work also touches the CLI base
(`workflow_runner`); this file lists only components. Its dependencies are
unchanged.

### `work/QUEUE.md`

Regenerated by `bb work:queue`. rn-04 moves from the unassigned table to the
reliability-taxonomy theme section. The trailing blank line the generator
writes was trimmed, as in main's copy, so markdownlint passes.

## Claims checked against main

Each statement in the spec was traced to code or to a normative spec:

- `record-workflow-outcome!` is the only writer of `:metrics-store`
  (`agent/meta/loop.clj`). Its one caller is `workflow_runner`'s
  `trigger-meta-loop-after-workflow!`, called with the run's status and `nil`,
  and skipped for `:cancelled`. Only `run-workflow-from-spec!` calls it;
  `resume-workflow-from-spec!` goes through that function. `run-workflow!`
  (named workflows), `chain.clj`, `plan_executor.clj` and `resume.clj` record
  no outcome.
- `run-workflow-from-spec!` creates an event stream per run. DAG task
  sub-workflows inherit the parent's `:event-stream` (`dag_sub_workflow.clj`),
  and publish their phase and gate events on it under their own workflow ids.
- A spec-driven run has one terminal event. The CLI lifecycle publishes it:
  `publish-completion-event` for a returned result, and
  `publish-failure-event!` with `:interrupted` when the pipeline throws
  (`execute-with-events`). The pipeline and DAG task sub-workflows run
  with `:skip-lifecycle-events true`. In 20 recent dogfood runs' event logs,
  every run that ended had exactly one terminal event, and DAG task logs had
  none.
- `:workflow/failed` carries `:failure/class` only when the publisher passes
  one. Neither CLI publisher, `publish-completion-event` nor
  `publish-failure-event!`, passes one; the spec has both pass it, and its
  SLI-6 criterion checks a returned and a thrown failure. The runner's own
  failed event (`runner_events.clj`) classifies through
  `runner_failure_event.clj`, but `run-workflow-from-spec!` runs the pipeline
  with `:skip-lifecycle-events true`, so a spec-driven run never publishes it.
  A named run (`run-workflow!`) runs the pipeline without that option and
  does publish it.
- `:workflow/phase-completed` is published twice per attempt of the five
  phase-software-factory phases: their `:leave` functions call
  `emit-phase-completed!`, and the runner's `complete-phase!` publishes it
  again. Other phases publish it only from the runner. In dogfood run 73 the
  one plan attempt published it twice, 20 ms apart, both with
  `:phase/duration-ms 302371`. In a canonical DAG task's log, all 12 phase
  attempts did the same.
- Gate events carry `:gate/id` and the workflow id, not the phase.
  `phase-software-factory`'s phase defaults run `:lint` in implement and
  verify, and `:codex-consultation` in plan and implement. In the same DAG
  task's log, all 44 gate events fell between their own phase's
  `:workflow/phase-started` and `:workflow/phase-completed`.
- The CLI calls the meta loop as `agent/record-workflow-outcome!`, defined in
  `agent/interface.clj` and delegating to `agent/interface/meta.clj`. No CLI
  namespace requires an agent namespace outside the interface.
- `sli.clj` reads `:status`, `[:metrics :duration-ms]`, `:passed?` and
  `:failure/class`, and filters windows on `:timestamp`. Envelopes set
  `:event/timestamp` to a `java.util.Date`.
- N1 §5.5.2 defines SLI-4 as first-attempt passes per gate type. N3 §3.21
  says consumers that count failures must not count cancellations. N3
  appendix A.1 records the two tool-event vocabularies.
- `subscribe!` and `unsubscribe!` are in the event-stream interface. The
  scope globs match existing directories. The theme and every `:blocks` and
  `:blocked-by` spec file exist.

## Merge order

The spec's statement that `compute-all-slis` leaves out an SLI with no
observations is true once miniforge-ai/miniforge#2970 merges. This PR should
merge after it.

## Testing Plan

- `ai.miniforge.spec-parser.interface/parse-spec-file` parses the spec:
  workflow type `:simple`, 6 acceptance criteria.
- `bb work:queue` regenerates `work/QUEUE.md`; markdownlint passes on it and
  on this document.

## Deployment

None. Work specs and planning files only; no code changes.

## Related

- Dogfood run 36: rn-04 "already satisfied".
- miniforge-ai/miniforge#2970: an SLI with no observations is left out, not a
  breach.

## Checklist

- [x] Every factual claim in the spec traced to main
- [x] Spec conforms to rule 021 (work-spec authoring)
- [x] Spec parses with the spec parser
- [x] `work/QUEUE.md` regenerated
