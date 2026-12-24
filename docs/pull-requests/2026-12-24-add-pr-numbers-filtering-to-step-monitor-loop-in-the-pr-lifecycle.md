<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Add :pr-numbers filtering to step-monitor-loop! in the pr-lifecycle...

**PR:** [#3297](https://github.com/miniforge-ai/miniforge/pull/3297)
**Branch:** `mf/add-pr-numbers-filtering-to-step-monitor-8a076b58`

## Summary

Add :pr-numbers filtering to step-monitor-loop! in the pr-lifecycle component.

## Files Changed

- `components/pr-lifecycle/src/ai/miniforge/pr_lifecycle/monitor_loop.clj` (modify)
- `components/pr-lifecycle/test/ai/miniforge/pr_lifecycle/monitor_loop_test.clj` (modify)

## Test Results

_No test artifacts available._

## Review Decision

**Decision**: conditionally-approved

The :pr-numbers filtering is correctly and completely implemented. The pure filterv step is inserted cleanly between the poll result and the cycle-dispatch reduce; stop-when-no-open-prs! is called when the filtered slice is empty, matching the spec contract exactly. All three spec-required tests are present — filter-to-subset, no-match-stops, absent-means-all — and 23,524 tests pass. Two nits: the mk-pr factory is duplicated across the two new layer-1 filter tests (rule 002 DRY), and :pr-numbers could be consolidated into the initial config destructuring to eliminate a second @monitor deref. Neither blocks.

### Known issues (non-blocking)

Merged with 2 unresolved non-blocking issue(s) recorded for follow-up:

- `components/pr-lifecycle/test/ai/miniforge/pr_lifecycle/monitor_loop_test.clj:160` — mk-pr is defined with identical shape inside both pr-numbers-filter-test and no-pr-numbers-watches-all-test — a DRY violation (rule 002). Same six field map, same string interpolation, defined in-line in two sibling tests.
- `components/pr-lifecycle/src/ai/miniforge/pr_lifecycle/monitor_loop.clj:303` — :pr-numbers is fetched via a second (get (:config @monitor) :pr-numbers) deref inside the :else branch, after the outer let already captured (:config @monitor) for poll-interval-ms/logger/worktree-path. Config is not mutated during loop execution so there is no live bug, but the two reads could observe different snapshots if that ever changes, and the inconsistency adds noise.
