<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent): translate a run's events into SLI metrics-store entries

## Overview

First of four changes for `work/rn-04-sli-slo-engine.spec.edn`: feeding the
reliability engine's metrics store from each spec-driven run's event stream.
This one adds the pure translation, `ai.miniforge.agent.meta.sli-feed`. Later
changes add the subscriber that applies its entries to the store, the failure
class on the CLI's terminal `:workflow/failed` event, and the CLI wiring that
replaces `record-workflow-outcome!`. Nothing calls `process-event` until the
subscriber lands; the order follows `pr-layering` (lowest stratum first,
wiring last).

## Changes in detail

`sli-feed/process-event` is one reducer step: a state and an event to a new
state and zero or more `{:entry-type :entry}` entries, each carrying the
event's `:event/timestamp` as `:timestamp`.

- SLI-1: `:workflow/completed` and `:workflow/failed` each give a
  `:workflow-metrics` entry with `:status`. `:workflow/cancelled` gives none
  (N3 §3.21: consumers that count failures MUST NOT count cancellations).
- SLI-6: a `:workflow/failed` event with `:failure/class` also gives a
  `:failure-events` entry.
- SLI-4: the first `:gate/passed` or `:gate/failed` for a workflow id, phase
  and gate id gives a `:gate-metrics` entry (N1 §5.5.2 counts first-attempt
  passes); later evaluations of that gate in that phase give none. The phase is
  the gate event's `:workflow/phase` (N3 §3.9). The current event-stream
  constructors leave it out, so for an event without one the state supplies
  the phase from the workflow id's latest `:workflow/phase-started`. Each DAG
  task publishes under its own workflow id, so each task's first evaluation
  counts.
- Any other event gives no entry and leaves the state unchanged.

## Testing plan

`sli-feed-test`: each SLI's entry and status; no entry for a cancellation, a
phase start or an unknown event; a failure class only when the event carries
one; a gate's passing retry after a failed first evaluation in the same phase
gives none; the same gate in two phases gives one entry each; two workflow ids
in different phases each keep their own phase and first evaluations; a gate
event before any phase-started event is still counted once; two gate events
that carry their own `:workflow/phase` give one entry each with no phase
start, and a gate event's own phase wins over a different tracked phase;
every entry's
timestamp is the event's. Each of these changes fails a test: keying the
first-attempt check without the phase, or without the workflow id; a phase
start that replaces the other workflow ids' phases; remembering only passed
evaluations; ignoring the event's own phase; preferring the tracked phase
to the event's.

## Deployment plan

No runtime change: nothing calls the new namespace yet.

## Related work

The spec `work/rn-04-sli-slo-engine.spec.edn`; the next change adds the
subscriber.
