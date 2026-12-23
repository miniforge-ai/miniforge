<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(phase): the workflow runner is the only publisher of phase lifecycle events

## Overview

Every software-factory phase attempt published `:workflow/phase-completed`
twice, and verify, review and release published `:workflow/phase-started`
twice. The workflow runner publishes both events for every phase, and the
phases published their own copies through `phase` telemetry. This PR removes
the phases' copies. Phases keep their milestone events.

The phases' copy of `:workflow/phase-completed` carried one field the runner's
lacked: `:phase/termination-reason`. Each phase's `:leave` now merges its
termination reason into the phase map, and the runner's event carries it from
there.

## Motivation

In a canonical run's event log, all 12 phase attempts of one DAG task had two
`:workflow/phase-completed` events, about 20 ms apart, with the same duration.
Anything that counts or times phase completions counts each one twice. The
SLI work in `work/rn-04-sli-slo-engine.spec.edn` left phase latency (SLI-2) out
of scope for this reason. The CLI's event display prints one line per
`:workflow/phase-completed` event (`display_event_line.clj`), so a run's
console shows `✓ Phase :verify success (45.2m)` twice. The dashboard's
workflow state collects the same events (`state/workflows/events.clj`).

The runner's copy is the one to keep:

- Its `:workflow/phase-started` names the expected agent, which the N3 event
  schema requires. The phases' copy passed no options, so it had none.
- Its publication receipt can refuse the phase boundary. The phases' copy was
  fire-and-forget.
- It covers every phase, including phases with no telemetry calls of their
  own (plan and implement published no phase-started).

## How this PR was made

The change was drafted by a subagent and then rebuilt by hand on top of the
two refactors it needed (phase telemetry stratum metadata, and splitting
`plan.clj` and `review_convergence.clj` to three layers), which landed first so
that this diff is only the fix. The rebuilt files were checked form by form
against the draft. Every claim below about callers and consumers was traced
in the code.

## Changes in Detail

### The runner's event carries the termination reason

- `phase_terminal/derive-termination-reason` is unchanged. plan, implement,
  verify, review and release each compute it once in `:leave` and merge it
  into the phase map, next to `:phase/status`.
- `workflow.runner-phase-event/data` forwards `:phase/termination-reason`
  from the phase result. The runner's result is that phase map
  (`execution-lifecycle/extract-phase-result`), and
  `event-stream/phase-completed` already copies the key into the event.
- review also merges `:review/cause` into its phase map, so the runner records
  it with the phase result. Neither copy of the event ever carried
  `:review/cause`: the event builder drops keys it does not know.

### Phases publish milestones only

- `phase.telemetry/emit-phase-milestone!` replaces `emit-phase-completed!` in
  each phase's `:leave`. It emits the same milestone events as before:
  `:phase/milestone-completed` and `:workflow/milestone-reached` on success,
  `:phase/milestone-failed` otherwise.
- verify, review and release call `emit-milestone-started!` in `:enter`
  instead of `emit-phase-started!`, keeping their milestone-started event.
- `emit-phase-started!` and `emit-phase-completed!` are removed from
  `phase.telemetry` and `phase.interface`. Nothing else called them.

Only the workflow runner runs phase interceptors
(`runner-preparation/build-pipeline` and `execution-step`), so no path is left
without phase lifecycle events.

### Spec

`work/rn-04-sli-slo-engine.spec.edn` explained SLI-2's exclusion by the
duplicate publisher and named `emit-phase-completed!`. The paragraph now says
SLI-2 stays out of that spec as a separate follow-up, and that the runner
publishes the event once per phase attempt.

### Tests

- `phase_completion_facts_test`: the projection carries the termination
  reason only when the phase map has one, and the runner's published event
  keeps it across a journal reopen.
- `review_cause_event_test`: the cause and termination reason are read from
  the returned phase map; one test checks the milestone payload still carries
  the cause.
- `implement_test` and `plan_test` read the termination reason from the phase
  map.
- `telemetry_test`: `emit-phase-milestone!` publishes exactly the milestone
  events, and the failure milestone carries the error message.
- `gate_failure_leave_test` and `plan_test` stub `emit-phase-milestone!`.

## Testing Plan

- `clj-kondo` and `bb lint:stratum-files` on every changed file: clean.
- `clojure -M:dev:test` on the `phase`, `phase-software-factory` and
  `workflow` test namespaces this diff touches, after each commit.

## Deployment Plan

No configuration change. Event consumers see one `:workflow/phase-completed`
per phase attempt instead of two, and one `:workflow/phase-started` for
verify, review and release.

## Related Issues/PRs

- `work/rn-04-sli-slo-engine.spec.edn`: SLI-2 (phase latency) can now count
  one `:workflow/phase-completed` per phase attempt.
- Built on miniforge-ai/miniforge#3030 (phase telemetry stratum metadata)
  and miniforge-ai/miniforge#3031 (the `plan.clj` / `review_convergence.clj`
  split).

## Checklist

- [x] One publisher per phase lifecycle event
- [x] Termination reason still reaches `:workflow/phase-completed`
- [x] Milestone events unchanged
- [x] Each commit passes its own tests
