<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# chore(work): file the finished resume-status spec

## Overview

`workflow-resume-status-handling.spec.edn` moves from `work/` to
`work/done/`. Its work is on main.

## Motivation

Agents read `work/` as the list of open work. This spec was tier `blocker`,
so it sat near the top of `work/QUEUE.md`, and a dogfood run could pick it up
and implement it again.

## Changes in Detail

1. The spec moves to `work/done/`. Each acceptance criterion, checked against
   main:
   1. A resume that ends in a non-terminal status exits non-zero:
      `terminal-statuses` in `resume.clj`, covered by
      `resume-workflow-non-terminal-status-throws-test`.
   2. `Resuming from phase` names the snapshot's phase: `resume-phase`,
      covered by `resume-phase-prefers-fsm-snapshot-test` with a snapshot at
      `:verify`.
   3. The resume event names the phase the run continues from:
      `:workflow/resumed` (#2553), covered by
      `an-accepted-resume-hands-the-runner-its-resume-facts-test`.
   4. A snapshot resume that completes still exits 0: `:completed` is in
      `terminal-statuses`, covered by `terminal-status-predicate-test`.
2. The `terminal-statuses` docstring points at the spec's new path.
3. `work/QUEUE.md` is regenerated with `bb work:queue`; only this spec's row
   changes.

The spec's open question, why `run-pipeline` returned `:running` from a
restored snapshot, has its own spec in `work/`:
`workflow-resume-fsm-advance-investigation.spec.edn`.

## Testing Plan

1. `bb work:queue` renders without this spec.
2. No behavior changes: the one Clojure edit is a docstring.
