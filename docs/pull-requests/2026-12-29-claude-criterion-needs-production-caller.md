<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): a criterion about the system needs code the system runs

## Overview

PR #3604 and PR #3631 made a read that no code writes a blocking review issue, and had the planner name each read's
writer. A dogfood run passed with a new component that nothing outside its tests calls. Its reads have writers, so
neither rule applied. The reviewer prompt now blocks an acceptance criterion about what the system does when only tests
call the code that meets it. The planner prompt now puts such a criterion in a task that changes the code on that path.

Base branch: `main`.

## Motivation

A dogfood run of the OPSV agent-budgets spec passed: every task, the run-level review and release. Its first
acceptance criterion reads "Every measured invocation records backend usage, stop reason, turns, and tool-call count".

- The run added a component, `opsv-adapter-agent-budget`, with observation, overflow, experiment and verification
  namespaces and their tests.
- Outside the component, only `deps.edn`, `bb.edn`, `projects/miniforge/deps.edn`, its resource file and the spec name
  it. No source or test file outside it requires any of its namespaces.
- The observation functions read `:stop-reason` and `:tool-call-count` from a response map. Agent responses carry those
  keys, in `implementer.clj` and `planner.clj`, so the no-writer rule correctly found writers.
- No agent invocation calls the functions, so no invocation records anything. The spec's scope includes
  `components/agent/src/**`, where that call would go, and the run changed nothing there.
- The run also added six optional `:llm/*` usage fields to the event-stream `LLMResponse` schema. Nothing outside the
  schema and a docstring names them.

Neither rule asks whether the system runs the new code, so the criterion passed with code that only tests reach.

## Changes in Detail

| File | Change |
|------|--------|
| `components/agent/resources/prompts/reviewer.edn` | New item after "A read with no writer": "New code that nothing calls". When a criterion says what the system does, the reviewer searches with `context_grep` for the code outside tests that calls the new code on that path. A registration the system loads, such as a `defmethod` or a registry entry, counts as a caller. If only tests reach the new code, the criterion is not met, which is `:blocking`. A function's parameters count as reads with no writer when nothing outside tests calls the function. A criterion about the new code alone, such as what a function returns, needs no caller. |
| `components/agent/resources/prompts/planner.edn` | Guideline 3 (Acceptance Criteria) adds: a criterion that says what the system does goes in a task that changes the code on that path, and the criterion names that code. |
| `components/agent/test/ai/miniforge/agent/prompts_test.clj` | `test-prompts-trace-new-code-to-its-caller` checks the whole reviewer item and the planner sentence. |

- The reviewer item names `context_grep` for the same reason as #3604: the reviewer may not call the native Grep tool.
- Counting registrations keeps a new `defmethod` or registry entry, which no code calls by name, from being blocked.
- The exemption keeps a task that builds a function for a later task to wire from being blocked. The planner sentence
  is what makes the later task exist.
- `:prompt/version` is unchanged in both prompts, as in #3604 and #3631.

## Testing Plan

- `prompts-test` passes with the new test.
- With main's prompts and the new test, both new assertions fail.
- clj-kondo reports no errors or warnings on the changed test file, and stratum-lint leaves it unchanged.
- The pre-commit hook passed for the commit.

## Deployment Plan

None. The prompts load from resources on the next run.

## Related Issues/PRs

- #3604 added the reviewer's no-writer rule. Its PR doc is `docs/pull-requests/2026-12-27-claude-reads-need-a-writer.md`.
- #3631 added the planner's writer instruction. Its PR doc is
  `docs/pull-requests/2026-12-28-claude-plan-reads-need-a-writer.md`.
- The agent-budgets spec lists two specs still open in `work/` as blockers: the OPSV workflow and the OPSV CLI/TUI
  drift specs. Those do not change this finding: the criterion names agent invocations, which exist on main.

## Checklist

- [x] The new checks fail without the change and pass with it
- [x] `bb pre-commit` passes (no `--no-verify`)
- [ ] CI green
- [ ] Copilot review addressed
