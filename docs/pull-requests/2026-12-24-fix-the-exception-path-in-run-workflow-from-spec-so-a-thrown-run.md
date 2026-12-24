<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Fix the exception path in run-workflow-from-spec! so a thrown run...

**PR:** [#3293](https://github.com/miniforge-ai/miniforge/pull/3293)
**Branch:** `mf/fix-the-exception-path-in-run-workflow-f-8936942f`

## Summary

Fix the exception path in run-workflow-from-spec! so a thrown run moves its

## Files Changed

- `bases/cli/resources/config/cli/messages/en-US.edn` (modify)
- `bases/cli/src/ai/miniforge/cli/workflow_runner.clj` (modify)
- `bases/cli/src/ai/miniforge/cli/workflow_runner/spec_kanban.clj` (modify)
- `bases/cli/test/ai/miniforge/cli/workflow_runner/kanban_test.clj` (modify)

## Test Results

_No test artifacts available._

## Review Decision

**Decision**: conditionally-approved

No blocking issues. finish-spec-on-throw! correctly implements the exception-path cleanup contract: spec moves to work/failed/ via move-spec!, manifest is repointed when workflow-id is non-nil, the function strictly returns nil on every exit path so the original exception propagates unchanged, InterruptedException re-interrupts the thread before returning, and the non-work-spec case is a silent no-op. All five spec-required test scenarios are covered. The one warning is a possible checkpoint-root mismatch between the exception path (opts) and the happy path (result) when the pipeline normalises that value — worth verifying against paths/resolve-checkpoint-root before this ships.

### Known issues (non-blocking)

Merged with 2 unresolved non-blocking issue(s) recorded for follow-up:

- `bases/cli/src/ai/miniforge/cli/workflow_runner/spec_kanban.clj:148` — finish-spec-on-throw! resolves the checkpoint root with (get opts :checkpoint/root) in workflow_runner.clj, but the happy-path finish-spec! uses (:execution/checkpoint-root result). If the pipeline normalizes or absolutizes the opts value before writing it into the result (e.g. via paths/resolve-checkpoint-root), the manifest repoint on the throw path will pass the wrong root to record-spec-path! — it will look in the wrong directory for the manifest, the lock acquire will fail or find no file, and the anomaly warning will fire. The thrown run's spec still moves to work/failed/ correctly; only the manifest repoint is at risk.
- `bases/cli/src/ai/miniforge/cli/workflow_runner.clj:318` — The added comment 'finish-spec-on-throw! is a no-op for non-work specs and never re-throws' describes WHAT the function does (rule 009: comment WHY, not WHAT). The last clause ('so the original exception propagates unchanged') is the genuine why.
