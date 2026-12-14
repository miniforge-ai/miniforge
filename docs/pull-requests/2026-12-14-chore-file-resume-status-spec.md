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

What the command did report was wrong in eight cases:

1. The count of remaining phases included the ones before the snapshot's phase.
2. A retry of a failed run starts at the first phase that has to run again, but
   the phase its snapshot had recorded was printed, and published in the
   `:workflow/resumed` event. The event also gave the snapshot's state, such as
   `:failed`, though a terminal run never becomes active again (N2 §8.1).
3. In a pipeline that names a phase twice, the first entry was always assumed.
4. `:opsv/verify` was printed as `verify`.
5. The failure said the FSM "did not advance from the snapshot", which the
   command does not check, and gave the id of the resumed run even when a new
   attempt's events are under another id.
6. A run that stopped at `:running` printed `Resumed workflow completed` and
   then failed.
7. A run that returned no status at all left a blank where the failure names the
   status.
8. With every phase complete in a run not recorded as completed, it printed `All
   phases already completed.`, published a resume at the last phase, and failed
   on an empty pipeline without running anything.

The rest of the spec was already on main. Agents read `work/` as the list of
open work, so a `blocker` spec left there could be picked up and implemented
again.

## Changes in Detail

1. `resume.clj`: the state and phase come from the snapshot only when the run
   continues that snapshot. A retry of a failed or cancelled run reports
   `:checkpointed` and the first phase of the trimmed pipeline. The printed
   line, the `:workflow/resumed` event and the failure all read the same
   `resume-facts`.
2. `skipped-phases` uses the phase index the snapshot recorded when that entry
   is the resume phase, else the first entry of that phase.
3. `phase-label` prints a phase with its namespace. The command's messages that
   dropped the namespace now use it.
4. The non-terminal failure's message and data carry the phase and the attempt's
   run id. The message no longer states a cause, and it says `(none)` when there
   is no status. The completion line is printed only for a run that finished.
5. `refuse-nothing-left!` refuses a run with no phase left before an attempt
   starts, and names `--from-phase`. It still exits non-zero, as before. A
   workflow that defines no pipeline runs its legacy phases and is not refused.
6. The spec moves to `work/done/`, the `terminal-statuses` docstring points at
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

1. The five resume test namespaces pass: 46 tests, 192 assertions.
2. `a-resume-reports-the-phase-it-starts-at-test` runs the resume command and
   checks the printed line and the event's facts for a snapshot past the first
   phase, a namespaced phase, a failed run, a repeated phase, and an index that
   does not match.
3. `a-non-terminal-resume-names-its-phase-and-run-test` checks the failure of a
   quiet new attempt.
4. `a-resume-prints-one-outcome-test` checks that a resume prints the completion
   line or fails, never both, and the failure of a run with no status.
5. `a-new-attempt-carries-the-runs-workspaces-test` now has a workspace from a
   phase that never completed, which a plain retry must keep.
6. `a-run-with-no-phase-left-is-refused-test` covers such a run with and without
   a failed snapshot, the same run with `--from-phase`, and a workflow with no
   pipeline.
7. Undoing each change on its own fails at least one of these tests.
