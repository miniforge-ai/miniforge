<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(cli): mf resume hands the runner its resume facts instead of publishing them

## Overview

`mf resume` no longer publishes `:workflow/resumed` itself. It passes the
same facts to `run-pipeline` as `:resume-from`. The runner then publishes
`:workflow/resumed` as the run's start event, in place of `:workflow/started`.

## Layer

Interface (`bases/cli`). Base branch: `main`. Depends on: #2770, which adds
`:resume-from` to the runner. Merge it after #2770: without the runner
change, a resume would publish `:workflow/started` and no `:workflow/resumed`.

## Motivation

N3 §3.21 says a resumed run must not re-emit `:workflow/started`. Before this
change, `mf resume` published `:workflow/resumed` from its `:on-run-owned`
hook. The runner then published `:workflow/started` as well, on both resume
paths.

With `:resume-from`, the runner publishes one start event, `:workflow/resumed`.
It carries the run fields, including the correlation id. The operator's
resume launcher (`await-start!`) takes that id as start evidence. A refused
publication fails the run before any phase.

## Changes in Detail

1. `resume.clj`:
   1. New `resume-facts` builds `{:from-state :from-phase :skipping}` from
      the helpers that built the event before: `resumed-from-state`,
      `resume-phase` and `skipped-phases`.
   2. `resume-workflow` passes them as `:resume-from`. The `:on-run-owned`
      hook keeps `es/continue-sequence!` and a new attempt's inherited
      `:workspace/persisted` events. It no longer publishes `:workflow/resumed`.
   3. Every phase completed, the run not marked completed, and no snapshot:
      no phase is left to name. Before, no `:workflow/resumed` was published
      and the run started with `:workflow/started`. Now the facts name the
      pipeline's last phase, so the run still starts as a resume. N3 makes
      `:from-phase` required, so the facts must name some phase.
2. Event order is unchanged: workspace events in the hook, then
   `:workflow/resumed` at admission.

## Testing Plan

1. `resume_test.clj`:
   1. `an-accepted-resume-hands-the-runner-its-resume-facts-test`: the four
      cases that checked the published event now check `:resume-from`. Each
      checks the facts make a valid `:workflow/resumed` draft. The CLI
      publishes no `:workflow/resumed` itself.
   2. The every-phase-completed case now names the last phase.
   3. `a-resume-continues-the-runs-sequence-test`: the test publishes the
      runner's `:workflow/resumed` from the captured facts. In place, it is
      numbered after the saved events; a new attempt starts at 0.
   4. `a-new-attempt-carries-the-runs-workspaces-test`: an in-place resume
      publishes nothing itself.
   5. The snapshot test checks the facts.
2. `resume_spec_drift_test.clj`: `--force` runs the resume with `:resume-from`.
3. Run locally: the resume, spec-drift, checkpoint-warning, pin, pin-root,
   resume-launcher and exit-code namespaces.

## Deployment Plan

Merge after #2770. No configuration change.

## Related Issues/PRs

1. #2770: `run-pipeline` `:resume-from`.
2. #2553 (merged): publishes `:workflow/resumed` from `mf resume`.
3. #2741 (merged): `:on-run-owned`.

## Checklist

- [x] Tests updated
- [x] Rules review against the pinned standards
- [ ] CI green
- [ ] Copilot review addressed
