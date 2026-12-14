<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(cli): a resume reports the phase and run it really starts at

## Overview

`mf resume` now reports where a resume really starts: the phase, how many phases
are left, and, when the run stops without finishing, the id of the run whose
events to read. That finishes `workflow-resume-status-handling.spec.edn`, so it
moves to `work/done/`.

## Motivation

The spec asks for a failure message that names the phase the snapshot left off
at. The message gave only the status and the workflow id, and `--quiet` hides
the separate `Resuming from phase` line, so a quiet resume never said where it
started.

What the command did print was wrong in five cases:

1. The count of remaining phases included the ones before the snapshot's phase.
2. A retry of a failed run starts at the first phase that has to run again, but
   the phase its snapshot had recorded was printed, and published in the
   `:workflow/resumed` event.
3. In a pipeline that names a phase twice, the first entry was always assumed.
4. `:opsv/verify` was printed as `verify`.
5. The failure said the FSM "did not advance from the snapshot", which the
   command does not check, and gave the id of the resumed run even when a new
   attempt's events are under another id.

The rest of the spec was already on main. Agents read `work/` as the list of
open work, so a `blocker` spec left there could be picked up and implemented
again.

## Changes in Detail

1. `resume.clj`: the phase comes from the snapshot only when the run continues
   that snapshot. A retry of a failed or cancelled run uses the first phase of
   the trimmed pipeline.
2. `skipped-phases` uses the phase index the snapshot recorded when that entry
   is the resume phase, else the first entry of that phase. The printed count
   and the `:workflow/resumed` event both use it.
3. `phase-label` prints a phase with its namespace. The command's messages that
   dropped the namespace now use it.
4. The non-terminal failure's message and data carry the phase and the attempt's
   run id. The message no longer states a cause.
5. The spec moves to `work/done/`, the `terminal-statuses` docstring points at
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

1. The five resume test namespaces pass: 44 tests, 182 assertions.
2. `a-resume-reports-the-phase-it-starts-at-test` runs the resume command and
   checks the printed line and the event's facts for a snapshot past the first
   phase, a namespaced phase, a failed run, a repeated phase, and an index that
   does not match.
3. `a-non-terminal-resume-names-its-phase-and-run-test` checks the failure of a
   quiet new attempt.
4. Undoing each change on its own fails at least one of the two.
