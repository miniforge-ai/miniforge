<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# chore(work): a spec for keeping a run's gate denial history across a resume

## Overview

A new work spec, `work/gate-denial-history-survives-resume.spec.edn`. A run
that is resumed keeps its record of earlier gate denials.

## Motivation

A repair pass is told what earlier rounds were denied for, so that it does
not bring a denied fault back.

1. `execution-lifecycle/record-gate-failures` appends each denial to
   `:execution/gate-failure-history`. `[:execution/phase-results <phase>]`
   keeps only the latest result.
2. `implement-context/earlier-gate-failures` reads the history. The prompt
   shows it under `Earlier gate denials — keep these fixed`.
3. `checkpoint-store-records/build-machine-snapshot` keeps the keys in
   `persisted-execution-keys`. The history is not one of them. The docstring
   of `ai.miniforge.workflow.context` says `Not persisted` for it.

So a run stopped and resumed inside a repair loop starts its next implement
pass with the latest denial only. Dogfood run `5f5ea923` (2026-12-28) had
three denied verify rounds in a row. A resume after the second would have
dropped the first.

## Changes in Detail

1. `work/gate-denial-history-survives-resume.spec.edn`: the new spec. Tier
   medium, theme `dogfood-resilience`.
2. `work/QUEUE.md`: regenerated, with one new row.

The spec keeps the history on a new attempt from a failed run too. That
attempt continues the worktree the denials were raised on.

## Testing Plan

1. The spec file reads as EDN and holds every key the work-spec rule
   requires.
2. `bb work:queue` lists it under `dogfood-resilience` at tier medium.
3. Each statement about the code was checked against `main`.
   1. The history: `record-gate-failures`, `earlier-gate-failures` and the
      prompt heading.
   2. The snapshot: `persisted-execution-keys`, `build-machine-snapshot`,
      `restore-context`, `reset-terminal-snapshot-fields` and
      `checkpoint-format-version`.
   3. The tests: `pr-choice-workflow` and `resumed` in `context_test.clj`.

## Deployment Plan

No deployment steps. Only a work spec and the queue change.

## Related Issues/PRs

[#3596](https://github.com/miniforge-ai/miniforge/pull/3596) put the
`--no-pr` choice in the same snapshot. Its tests in `context_test.clj` are
the form the spec asks for.

## Checklist

1. The spec names functions, not line numbers.
2. Each acceptance criterion is one test.
3. `work/QUEUE.md` is regenerated.
