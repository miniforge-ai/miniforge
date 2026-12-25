<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Add :pr-numbers config support to step-monitor-loop! in the...

**PR:** [#3304](https://github.com/miniforge-ai/miniforge/pull/3304)
**Branch:** `mf/add-pr-numbers-config-support-to-step-mo-c6f6010f`

## Summary

Add :pr-numbers config support to step-monitor-loop! in the pr-lifecycle component.

## Files Changed

- `components/pr-lifecycle/resources/config/pr-lifecycle/messages/system.edn` (modify)
- `components/pr-lifecycle/src/ai/miniforge/pr_lifecycle/monitor_loop.clj` (modify)
- `components/pr-lifecycle/test/ai/miniforge/pr_lifecycle/monitor_loop_test.clj` (modify)

## Test Results

_No test artifacts available._

## Review Decision

**Decision**: conditionally-approved

The implementation is correct and complete. The pure filter-by-pr-numbers helper correctly handles all three cases (nil → pass-through, #{} → empty, populated set → filter). The updated step-monitor-loop! correctly unifies the original two empty-check branches (raw empty poll and filtered-to-empty) into a single (empty? prs) guard after applying the filter — both the unscoped (pr-numbers nil) and scoped paths reach the same stop code. The localization improvement (replacing the hardcoded 'PR monitor loop stopped' string with a catalog lookup) is a good incidental cleanup. All four specified tests are present and cover nil, populated, empty-set, scoped-stop, and unscoped-regression scenarios; with-redefs binding names are plain symbols (not var-quoted) as required, and private-function access uses #' correctly. The only nit is a second @monitor dereference inside the :else branch that could be folded into the outer destructuring.

### Known issues (non-blocking)

Merged with 1 unresolved non-blocking issue(s) recorded for follow-up:

- `components/pr-lifecycle/src/ai/miniforge/pr_lifecycle/monitor_loop.clj:299` — step-monitor-loop! dereferences @monitor twice for config: once in the outer let (binding poll-interval-ms, logger, worktree-path) and again inside the :else branch to read :pr-numbers. No correctness issue — :config is stable during a cycle — but it's inconsistent with the outer destructuring pattern and the second deref is avoidable.
