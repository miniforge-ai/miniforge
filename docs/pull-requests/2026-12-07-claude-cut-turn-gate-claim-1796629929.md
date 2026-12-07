<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# docs(implement): correct why a cut turn's gates can deny it

## Overview

The PR doc for #2661 and the comment on
`leave-implement-retries-a-cut-turn-its-gates-denied-test` say that a cut
implement turn has no `:output`, so its gates always deny it. That is wrong.
`enter-implement` records the codex consultation on failed results too
(`codex-pin/attach-consultation` sets `[:output :codex/consultation]`), so a
cut turn has an `:output`, and a gate such as `:syntax` passes an output with
no `:content`. A gate can still deny a cut turn: `:stale-references` reads the
worktree, where the cut turn's partial work still is.

Both texts now say that a gate can deny a cut turn, and why. The behaviour
of #2661 is unchanged: `leave-implement` checks for a cut before the
gate-denial arm, so a denial, when there is one, does not end the phase.

## Changes in Detail

- `docs/pull-requests/2026-12-07-claude-max-turns-cut-detected-179661647316906.md`:
  the Behaviour change paragraph.
- `phase_software_factory/implement_test.clj`: the comment on
  `leave-implement-retries-a-cut-turn-its-gates-denied-test`. No code change.

## Testing Plan

- Each claim checked against the source: `execution-transition/apply-gate-validation`
  runs gates on error results; `codex-pin/attach-consultation` sets
  `[:output :codex/consultation]` on failures; `gate.syntax/check-syntax`
  reads `""` for an artifact with no `:content`, which parses; the
  `:stale-references` gate resolves its base and diff in the worktree.
- `ai.miniforge.phase-software-factory.implement-test` passes.

## Deployment Plan

No deployment step.

## Related Issues/PRs

- Corrects text merged in #2661 (d21805c).
