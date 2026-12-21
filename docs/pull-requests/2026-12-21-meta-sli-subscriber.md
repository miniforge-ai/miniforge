<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent): apply a run's SLI entries to the metrics store

## Overview

Second of four changes for `work/rn-04-sli-slo-engine.spec.edn`: feeding the
reliability engine's metrics store from each spec-driven run's event stream.
The first change added the pure translation, `sli-feed/process-event`. This
one adds `ai.miniforge.agent.meta.sli-subscriber`, which registers a
subscriber on a run's event stream and appends each event's entries to the
meta loop's `:metrics-store` atom. Nothing calls `subscribe-to-run!` until
the CLI wiring lands; the order follows `pr-layering` (lowest stratum first,
wiring last).

## Changes in detail

`subscribe-to-run!` takes the event stream, the metrics-store atom, a
subscriber id and the SLI windows the reliability engine computes (its
config's `:windows`), and returns the id; `es/unsubscribe!` with that id
stops it.

- Each subscription keeps its own reducer state in a private atom holding
  `[state entries]`. One `swap!` steps that state with `process-event` and
  yields the event's entries. A stream without the publication journal
  delivers on each publisher's thread, so two DAG tasks publishing at once
  run the callback at once; a read of the state followed by a separate write
  would let both events step from the same state, and two first evaluations
  of one gate would each count as the first.
- The entries are appended to the store under their `:entry-type` with one
  `swap!` per event. Existing keys and their vectors are kept, so the meta
  loop's empty store shape survives.
- Every event goes to `process-event`; it already gives no entry for an
  event it does not translate, so the subscriber has no filter of its own
  that could drift from the reducer's event list.
- The store keeps only entries inside the longest of those windows, as the
  spec's constraint and last acceptance criterion require: the `swap!` that
  appends an event's entries also drops, from each vector it appended to,
  the entries whose `:timestamp` is not after now minus that window. This
  is the test the engine's window filter applies, so no SLI reads an entry
  dropped. Vectors the event did not append to are left as they are.
- The window lengths are a `case` in the subscriber that repeats the ones
  `components/reliability` measures with; that component keeps its own
  private, and the spec does not allow changing it. A window the `case`
  does not name fails at subscribe time, the way the engine's own `case`
  fails for it. The windows are trusted here; the CLI wiring that reads
  them from the engine's config is where they enter.
- Diagnosis reads the store's `:failure-events` without a window. Once the
  CLI wiring subscribes runs, it sees only the failure events inside the
  longest SLI window, `:7d` by default, rather than every one since the
  process started.
- Tests: the event factory from `sli-feed-test` moves to a shared
  `sli-fixtures` test namespace, and both SLI tests use it, as
  `testing/standards` asks of a helper used by two test files in one
  component. With its helper gone, the stratum lint moves each
  `sli-feed-test` form down one layer; no assertion changes.

## Testing plan

`sli-subscriber-test`, on a real in-memory event stream: terminal workflow
events land under `:workflow-metrics` and `:failure-events` with the event's
timestamp; the phase from `:workflow/phase-started` and a gate's first
attempt carry across events in one subscription; entries append to the
store's existing vectors and a cancellation leaves the store unchanged; the
returned id is the one `es/unsubscribe!` takes, and nothing lands after it.
Subscribed with `[:1h :7d]` to a store holding a `:workflow-metrics` entry
eight days old and one a day old, the next workflow event leaves the day-old
entry and the new one: the eight-day-old entry is gone, and the day-old
entry shows that the longest window, not the first, sets how long entries
are kept.

The concurrent-delivery test publishes two copies of one gate's first
evaluation from two threads, with `process-event` redefined so the first
two steps each wait for the other. Exactly one `:gate-metrics` entry must
land.

Each of these changes fails a test: reading the state and writing it back
in two steps (the concurrent-delivery test gets two entries); stepping every
event from the initial state (the carried-phase test and the
concurrent-delivery test); replacing the store's vector instead of
appending to it (the workflow-outcome test); leaving out the drop, or
keeping entries for the shortest window instead of the longest (the
expired-entries test).

## Deployment plan

No runtime change: nothing calls the new namespace yet.

## Related work

The spec `work/rn-04-sli-slo-engine.spec.edn`; the previous change added
`sli-feed`. The next change adds the failure class to the CLI's terminal
`:workflow/failed` event.
