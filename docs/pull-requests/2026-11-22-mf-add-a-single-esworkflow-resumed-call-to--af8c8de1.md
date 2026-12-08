<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(cli): publish :workflow/resumed when a run is resumed

## Overview

`miniforge resume <id>` now publishes one `:workflow/resumed` event before
the pipeline runs. The event names the phase the run resumes at, the FSM
state it continues from, and the phases it skips. This implements
`work/workflow-resume-emits-resumed-event.spec.edn`, now moved to
`work/done/`.

## Motivation

The event type, schema, message and constructor all existed; nothing in
production called the constructor. A resumed run's event log looked like a
run that started mid-pipeline.

## How this PR was made

MiniForge wrote the first commit in a dogfood run on 2026-11-08 (workflow
`daa04499`). Its verify, review and policy gates passed. Its release failed
to open the PR because of a `gh` head-detection bug, fixed in #2471. The PR
was then opened by hand with the `--head` form #2471 uses.

Copilot's review of that commit found three bugs, and running the resume
tests found more. The later commits fix them.

## Changes in Detail

1. `bases/cli/src/ai/miniforge/cli/main/commands/resume.clj`:
   1. Publishes `:workflow/resumed` through the existing
      `es/workflow-resumed`, after every refusal check and before
      `run-pipeline`.
   2. `resume-phase` (was `resume-print-phase`) returns the phase keyword.
      The printed line uses its name; the event keeps the keyword, so a
      namespaced phase such as `:opsv/verify` keeps its namespace. Before,
      the event rebuilt the keyword from the printed name and lost it.
   3. `resumed-from-state`: the snapshot's FSM state keyword
      (`fsm/current-state`), else `:checkpointed`. Before, the event carried
      the whole `:execution/fsm-state` map, which fails the
      `:workflow/resumed` schema.
   4. `skipped-phases`: the full pipeline's phases before the resume phase,
      or `[]` when that phase is not in the pipeline. Before, a missing
      phase made every phase look skipped.
   5. No event when no phase remains to name. The schema requires a
      `:from-phase` keyword, and nothing is left to resume.
   6. The resume phase is looked up once and shared by the printed line
      and the event.
   7. The new stream continues the run's sequence numbers from its saved
      events (`es/continue-sequence!`, from #2599), so a run resumed under
      its own id does not number its events from 0 again (N3 §3.21). The
      reset predates this PR and covered every event the resume
      published; Copilot found it on the new event. A new attempt has no
      saved events under its id and still starts at 0. The run's events
      are read a second time for this: `reconstruct-context` reads them
      but returns only a count.
   8. From the dogfood commit: a second `throw-resume-anomaly!` on the
      workflow identity is removed. `resolve-resume-workflow` already
      throws on that same value before returning it. The unknown-phase
      print fallback now comes from the message catalog
      (`:cp/unknown-fallback`, same text).
2. Tests:
   1. Five resume test files stubbed the event stream as the keyword
      `:event-stream`. The event constructor reads the stream, so nine
      tests errored. They now use a real stream with no sinks.
   2. The in-place workspace test expected no events; it now expects only
      the resume event.
   3. New: one event before `run-pipeline` in the spec's five-phase example
      with no snapshot. Also a failed phase as the resume phase, a
      `--from-phase` rewind, and a snapshot parked in a namespaced phase.
      Also no event when no phase remains, none when spec drift refuses the
      resume, and one with `--force`. Events are checked against the real
      schema through `es/prepare-current-publication`.
   4. New: with 7 numbered events saved in the run's directory, a resume
      under the run's own id numbers its event 7; a new attempt numbers
      from 0.

Not changed: a restored snapshot without `:execution/current-phase` is
reported at the pipeline's first phase. The printed line already did this,
and the spec defines the event's phase as the printed one.

## Testing Plan

1. The five resume test files: 41 tests, 170 assertions, 0 failures.
2. With the dogfood commit's `resume.clj`, the new tests fail 7
   assertions: the namespaced phase, the FSM state, and the event with no
   phase. Without the sequence change, the sequence test fails (0, not 7).
3. Every `bases/cli` test namespace, run locally: 606 tests, 9 failures.
   The same 9 fail on `main` at `ed0986fe7`, in
   `config-schema-source-scan-test` and `resume-records-test`, which this
   PR does not touch.
4. The PR's `Test` check does not run base tests here. Its stable-derived
   scope selected no bases for this PR. So the green check on the dogfood
   commit never ran the resume tests that failed.
5. CI runs the rest.

## Deployment Plan

None. Takes effect on the next resume.

## Related Issues/PRs

1. #2471: `gh pr create --head`, the release fix that blocked this run.
2. #2459: reviewer prompt overflow fixed before this run.
3. #2599: `es/continue-sequence!`, which this PR calls.

## Checklist

- [x] Spec acceptance criteria covered by tests
- [x] Tests fail on the dogfood commit and pass here
- [x] Rules review against the pinned standards
- [ ] CI green
- [ ] Copilot review addressed
