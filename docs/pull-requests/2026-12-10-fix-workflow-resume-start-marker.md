<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): a resumed run starts with :workflow/resumed, not :workflow/started

## Overview

Adds the `:resume-from` option to `run-pipeline`. With it, admission publishes
`:workflow/resumed` as the run's start event and never `:workflow/started`.
The event names the state and phase the run continues from and the phases it
skips. It also carries the run fields `:workflow/started` carries. A refused
publication fails the run before any phase, as a refused `:workflow/started`
does.

## Layer

Application (`components/workflow`). The `mf resume` change that passes the
option is a separate `bases/cli` PR (rule 722). Base branch: `main`. Depends
on: nothing.

## Motivation

N3 §3.21 says a resumed run's sequence numbers must not reset, and
`:workflow/started` must not be re-emitted. `mf resume` calls `run-pipeline`
with `:skip-lifecycle-events false`. Admission then publishes
`:workflow/started` on every resume, in place or as a new attempt.

The runner, not the CLI, publishes the resume event, for three reasons:

1. The operator's resume launcher (`resume_launcher.clj`, `await-start!`)
   takes an event under the run id with the intervention's
   `:workflow-run/correlation-id` as start evidence. Today that is the runner's
   `:workflow/started`, through its run fields. A `:workflow/resumed` built by
   the CLI carries no correlation id.
2. A refused publication fails the run through the existing
   `runner-start/refused` path. The CLI would otherwise need its own refusal
   handling.
3. Admission runs inside the run's owner lock, so a resume refused because the
   run is live publishes nothing.

## Changes in Detail

1. `runner_events.clj`: new `publish-workflow-resumed!`. It builds
   `es/workflow-resumed` from `:from-state`, `:from-phase` and `:skipping`, and
   merges in `workflow-run-fields` with status `:running` at the resumed phase.
   Failures follow `publish-workflow-started!`: a value on current streams, a
   warning on legacy ones.
2. `runner_start.clj`: `admit!` takes `resume-from`. New `publish-start!`
   picks the event. `refused` records the refused event's type in the
   execution error.
3. `runner_session.clj`: `execute!` passes `(:resume-from opts)` to `admit!`.
4. `messages/en-US.edn`: `:warn/publish-resumed`.
5. `interface.clj` and `docs/architecture/workflow-component.md`: the option
   is listed with the other embedder options. `runner_checkpoint.clj`: the
   `report!` docstring names either start event.
6. DAG sub-workflows build their options from a fixed key list
   (`dag_sub_workflow.clj`) and skip lifecycle events, so a child run is
   unaffected.
7. `runner_events_test.clj` had layer headings but no stratum metadata. The
   pre-commit autofix added `:stratum` to every form and grouped forms by
   layer. The `publish-event!` websocket test moved to layer 0. Apart from
   the three added forms, the old and new files read as the same top-level
   forms.

## Consumers of the start event

The option changes nothing until `mf resume` passes it. Once it does:

1. In place, the run's original `:workflow/started` stays on disk. The TUI's
   start-row lookup, the dashboard summaries and `find-workflow-spec` still
   read it.
2. `resumable-in-place?` (`resume.clj`), the event cleanup sink and retention
   already count `:workflow/resumed` as a lifecycle event.
3. A new attempt has no `:workflow/started` under its own id. The readers
   still find it, with less detail:
   1. TUI live tail: the run's row comes after the bootstrap retries, not at
      once, because `:workflow/resumed` is a lifecycle type. It has no name,
      as with the runner's start event, whose spec has no `:name`.
   2. Dashboard: the name falls back to `Workflow <id>`, as it already does
      for the runner's start event, whose spec has no title. `:started-at` is
      empty.
   3. Supervisory state: no handler for `:workflow/resumed`. The first
      `:workflow/phase-started` creates the run's entity.
   4. `resolve-workflow-identity` takes the workflow type from the attempt's
      machine snapshot instead of its start event's spec.

## Testing Plan

1. `workflow_start_refusal_test.clj`:
   1. `a-resume-publishes-resumed-and-never-started`: an in-place resume from a
      machine snapshot and a new attempt under a fresh id. Each is admitted
      and enters its phase. Its first event is `:workflow/resumed` with the
      given facts and correlation id. No `:workflow/started` is published.
      Neither declares intent.
   2. `a-resume-naming-no-phase-...` and `a-resume-on-a-closed-journal-...`:
      both shapes, refused for facts that make no valid event and on a closed
      journal. Each fails with `:workflow-start-publication-failed` naming
      `:workflow/resumed`. No phase runs, and the failed checkpoint persists.
2. `runner_start_terminal_checkpoint_test.clj`:
   `a-resume-announces-its-checkpoint-after-resumed`. Admission publishes
   `[:workflow/resumed :workflow/machine-snapshot-written]`.
3. `runner_events_test.clj`: `publish-workflow-resumed!` publishes one event
   with the facts and the run fields, at the resumed phase. A nil stream is a
   no-op.
4. Run locally: the namespaces above, plus `workflow-start-intent`,
   `terminal-admission`, `terminal-cleanup`, `run-owner-lock`, `runner`,
   `runner-publication-refusal` and `phase-publication`.

## Deployment Plan

None. Nothing passes `:resume-from` until the `mf resume` PR.

## Related Issues/PRs

1. #2553: publishes `:workflow/resumed` from `mf resume`. A follow-up
   `bases/cli` change makes `mf resume` pass `:resume-from` instead.
2. #2741 (merged): `:on-run-owned`, where #2553 continues the run's event
   sequence while holding the owner lock.
3. #2599: `es/continue-sequence!`.

## Checklist

- [x] Tests added
- [x] Rules review against the pinned standards
- [ ] CI green
- [ ] Copilot review addressed
