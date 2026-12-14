<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(cli): a stalled resume names the phase it started from

## Overview

When a resumed run stops in a non-terminal status, the failure message now names
the phase it was resumed from, and `Resuming from phase` prints how many phases
are really left. That finishes `workflow-resume-status-handling.spec.edn`, so it
moves to `work/done/`.

## Motivation

The spec asks for a failure message that names the phase the snapshot left off
at. The message gave only the status and the workflow id, and `--quiet` hides
the separate `Resuming from phase` line, so a quiet resume never said where it
stopped.

The printed count was also wrong. A restored snapshot keeps the full pipeline,
so a run resumed at its third phase of four said "4 phases remaining" instead of
2.

The rest of the spec was already on main. Agents read `work/` as the list of
open work, so a `blocker` spec left there could be picked up and implemented
again.

## Changes in Detail

1. `resume.clj`: the non-terminal failure's message and its data carry the phase
   the run was resumed from.
2. `resume.clj`: the count leaves out the phases before the one the run resumes
   at. A resume without a snapshot already trims those phases, so its count does
   not change.
3. `resume-workflow-non-terminal-status-throws-test` drives the resume command
   with a snapshot at `:verify` in a four-phase pipeline. It checks the quiet
   failure's message and the non-quiet `Resuming from phase: verify (2 phases
   remaining)` line. Until now only the function that picks the phase was
   tested.
4. The spec moves to `work/done/`, the `terminal-statuses` docstring points at
   its new path, and `work/QUEUE.md` is regenerated. The criteria that were
   already met:
   1. A resume that ends in a non-terminal status exits non-zero
      (`terminal-statuses`).
   2. The resume event names the phase the run continues from
      (`:workflow/resumed`, #2553).
   3. A snapshot resume that completes still exits 0
      (`terminal-status-predicate-test`).

The spec's open question, why `run-pipeline` returned `:running` from a restored
snapshot, has its own spec in `work/`:
`workflow-resume-fsm-advance-investigation.spec.edn`.

## Testing Plan

1. The five resume test namespaces pass: 42 tests, 176 assertions.
2. The extended test fails when the count includes the skipped phases, when the
   phase comes from the pipeline's first entry, and when the message leaves the
   phase out.
