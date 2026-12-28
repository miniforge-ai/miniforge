<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): a plan names the writer of each value it reads

## Overview

PR #3604 made a read that no code writes a blocking review issue. This change closes the way around it that a dogfood
run found: the plan asked for the read. The planner prompt now asks the planner to name the writer of each value a
criterion reads, or to plan a task that writes it. The reviewer prompt now says that an acceptance criterion or plan
asking for a read does not exempt it.

Base branch: `main`.

## Motivation

A dogfood run of the outcome-evidence spec ran on main with #3604. The spec asks the evidence collector to record a
workflow's tier, degradation mode and SLI measurements.

- The plan's task described tests such as "`:outcome/tier` is projected when present in workflow-state". Nothing
  outside tests puts `:workflow/tier`, `:workflow/degradation-mode` or `:workflow/sli-measurements` on a workflow
  state.
- The first review applied the #3604 rule and blocked the three reads. It named the keys and said it found no writer.
- The implementer then read the values only from a caller's options. The second review blocked that change because
  the plan's criteria asked for workflow-state.
- The implementer restored the workflow-state reads. The third review and the run-level review approved them, and
  the run passed.
- In the approved code, no caller passes the options either. `auto-collect-evidence` in the interface still calls the
  three-argument arity. Three of the four new outcome fields are therefore never set outside the new tests, which
  build the workflow state by hand.

The rule held in one review and gave way in the next two because the plan required the read. The planner prompt had
no matching instruction. Its own exploration had looked for the workflow state's reliability fields, and it still
wrote the reads into the plan.

## Changes in Detail

| File | Change |
|------|--------|
| `components/agent/resources/prompts/planner.edn` | Guideline 3 (Acceptance Criteria) adds: when a criterion has new code read a value that other code in the repository produces, find the code outside tests that writes it with `context_grep` and name it in the criterion. If nothing writes it, add a task that writes it and make the reading task depend on that task. |
| `components/agent/resources/prompts/reviewer.edn` | The "A read with no writer" item adds that an acceptance criterion or plan asking for the read does not change the rule. The read meets the criterion only once the writer exists too. |
| `components/agent/test/ai/miniforge/agent/prompts_test.clj` | `test-prompts-trace-a-read-to-its-writer` gains two checks, one for the planner instruction and one for the reviewer's added sentence. |

- The planner instruction names `context_grep` because the planner may not call the native Grep tool. The planner
  prompt already lists `context_grep` among its tools.
- The instruction applies to values the repository produces, the same scope as the reviewer rule. User config and
  external API input have no writer in the repository.
- A task that adds the writer may fall outside a spec's scope. The run then fails on that edit rather than passing
  with a read that never gets a value.
- `:prompt/version` is unchanged in both prompts, as in #3604.

## Testing Plan

- `prompts-test` passes with the two new checks.
- With main's prompts and the new checks, both new assertions fail.
- clj-kondo reports no errors or warnings on the changed test file, and stratum-lint leaves it unchanged.
- The pre-commit hook passed for the commit.

## Deployment Plan

None. The prompts load from resources on the next run.

## Related Issues/PRs

- #3604 added the reviewer rule and the implementer instruction that this change extends. Its PR doc is
  `docs/pull-requests/2026-12-27-claude-reads-need-a-writer.md`.
- The outcome-evidence spec depends on the workflow-tiers spec, which is still open in `work/`. Nothing on main
  writes a workflow's tier yet.

## Checklist

- [x] The new checks fail without the change and pass with it
- [x] `bb pre-commit` passes (no `--no-verify`)
- [ ] CI green
- [ ] Copilot review addressed
