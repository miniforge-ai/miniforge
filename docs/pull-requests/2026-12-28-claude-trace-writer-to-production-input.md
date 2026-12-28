<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): a writer counts only when something outside tests feeds it

## Overview

PR #3604 made a read that no code writes a blocking review issue, and PR #3631 asked the planner to name each read's
writer. A dogfood run on main with both found two ways past the rule:

- A fallback default kept the read. The review suggested `(or (:k m) fallback)`, and the next review approved it.
- A writer existed, but it runs only on input that nothing outside tests produces. Neither the planner nor the
  reviewer followed the chain past the first writer.

The reviewer prompt now says that a default keeps the read, so the fix writes the value or removes the read. The
planner and reviewer prompts now say that a writer counts only when it runs outside tests. When it runs only on an
event or key that nothing outside tests produces, they search for that producer the same way.

Base branch: `main`.

## Motivation

A dogfood run of the external-dependency-health spec ran on main with #3604 and #3631. Its three tasks were approved,
and the run-level review approved on its second round. The run added a dependency-health attention rule to the
supervisory state.

- The run-level review blocked one read: the rule's message read `:dependency/name`, which nothing outside tests
  writes. The review suggested falling back to the dependency's id.
- The implementer applied the suggestion as written: `(or (:dependency/name dep) (str (:dependency/id dep)))`. The
  second review approved it. The message is now correct, but the code still reads a key that nothing writes.
- The rule's main input is the table's `:dependencies`. The accumulator writes that from `:dependency/health-updated`
  and `:dependency/recovered` events, so the planner and the reviewers treated it as having a writer. The third event
  the accumulator reads for it, `:supervisory/dependency-upserted`, has no emitter on main.
- The only code outside tests that emits those two events is `compute-cycle!` in the reliability engine. It emits them
  from `:dependency/incidents` and `:dependency/recoveries` in the metrics it receives.
- `compute-cycle!` is called outside tests only from the meta loop's `compute-reliability`. The loop's metrics store
  holds `:workflow-metrics`, `:phase-metrics`, `:gate-metrics`, `:tool-metrics`, `:failure-events` and
  `:context-metrics`. Only the SLI feed fills it, from a run's events. Nothing outside tests writes either dependency
  key.

Dependency health therefore never changes outside tests, and the new attention rule never fires. The tests passed
because they build the events and the table by hand.

## Changes in Detail

| File | Change |
|------|--------|
| `components/agent/resources/prompts/reviewer.edn` | The "A read with no writer" item adds two sentences. A writer counts only when it runs outside tests; if it runs only on an event or key that nothing outside tests produces, search for that producer the same way. A default such as `(or (:k m) fallback)` keeps the read, so the fix writes the value or removes the read. |
| `components/agent/resources/prompts/planner.edn` | Guideline 3 (Acceptance Criteria) adds the same writer sentence after the instruction to name the writer. The following sentence is rewrapped; its words are unchanged. |
| `components/agent/test/ai/miniforge/agent/prompts_test.clj` | `test-prompts-trace-a-read-to-its-writer` gains three checks: the writer sentence in the planner prompt, the same sentence in the reviewer prompt, and the default sentence in the reviewer prompt. `plan-names-the-writer` now spans the rewrapped planner text. |

- The default sentence is only in the reviewer prompt. In the dogfood run, the reviewer proposed the fallback.
- The search stops where the chain reaches input from outside the repository. The reviewer item already exempts user
  config and external API input, and that sentence is unchanged.
- Each hop costs the planner or reviewer more searches. In the dogfood run, the chain from the read to the missing
  keys passed through two writers: the accumulator and the reliability engine.
- `:prompt/version` is unchanged in both prompts, as in #3604 and #3631.

## Testing Plan

- `prompts-test` passes: 14 tests, 56 assertions, 0 failures.
- Against main's prompts, the three new checks fail. A Python regex check with the same patterns found no match.
- clj-kondo reports no errors or warnings on the changed test file. stratum-lint leaves it unchanged, and cljfmt
  reports it formatted.
- The pre-commit hook passed for the commit.

## Deployment Plan

None. The prompts load from resources on the next run.

## Related Issues/PRs

- #3604 added the reviewer rule that this change extends. Its PR doc is
  `docs/pull-requests/2026-12-27-claude-reads-need-a-writer.md`.
- #3631 added the planner instruction. Its PR doc is `docs/pull-requests/2026-12-28-claude-plan-reads-need-a-writer.md`.
- The external-dependency-health spec still lacks a feed of classified incidents into the meta loop's metrics. This
  change makes a future run plan that feed or fail on it, rather than pass without it.

## Checklist

- [x] The new checks fail without the change and pass with it
- [x] `bb pre-commit` passes (no `--no-verify`)
- [ ] CI green
- [ ] Copilot review addressed
