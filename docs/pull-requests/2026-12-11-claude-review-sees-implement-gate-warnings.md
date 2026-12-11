<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(review): the reviewer and implementer see implement's gate warnings

## Overview

A gate can pass a change and still return warnings. The workflow already
records the warnings of the implement phase's gates on the phase result
(`:phase/gate-warnings`), but no agent reads them. This PR passes them on:

1. The reviewer's prompt gains a "Gate Warnings" section, placed before the
   code, when implement's gates passed the change with warnings. The
   reviewer is told that a warning does not block, and to report one only
   when the code shows the problem, at the severity the problem itself has.
2. When implement runs again, after its own gates denied it or after
   verify or review sent the task back, the implementer's prompt lists the
   warnings implement's gates raised on the previous attempt, under "Gate
   warnings — check these", after any gate denials.

The implementer does not get verify's warnings. Verify's policy gates warn
on findings outside the forms a change edits, and the task does not ask the
implementer to fix those.

## Motivation

The operator chose to split the `:stale-references` gate. A removed function
or var name that a file still references keeps denying. A removed keyword
that a file still reads becomes a warning. A text search cannot tell whose
`:message` or `:config/key` a file reads, so every rule for keywords trades
false denials for missed cases. Every false denial this gate produced in
the Linux dogfood loop was on a keyword, and those denials started the
longest failure chains (runs 30, 45, 50 and 54). The reviewer sees the diff
and can judge which map a key belongs to.

A warning helps only if an agent reads it, and today none does. This PR is
that wiring. The gate change follows in a separate PR that depends on this
one.

The gate histories in the 118 dogfood checkpoint directories on this
machine hold 791 phase entries. The 326 implement entries carry no warning.
The 244 entries that do are verify's (223) and review's (21), all from
their policy gates. So this PR changes no prompt on current main; the
sections start to appear once the stale-references split lands.

## How this PR was made

1. Traced a gate's warnings: `execution-transition/gate-warnings` puts them
   on the phase result as `:phase/gate-warnings`, and the checkpoint store
   writes them to the gate history. Nothing else reads them.
2. Counted warnings by phase in the gate history of the dogfood runs on this
   machine.
3. Added the reviewer section and the implementer section, with tests for
   each. Both render gate results through one formatter, moved out of the
   implementer's prompt namespace.

## Changes in Detail

1. `components/phase-software-factory/src/ai/miniforge/phase_software_factory/review_task.clj`:
   `build-review-task` sets `:task/gate-warnings` from implement's
   `:phase/gate-warnings` when there are any.
2. `components/agent/src/ai/miniforge/agent/gate_findings.clj` (new):
   `finding->text` renders one finding as a `- [gate] message` line with
   its files, matching lines and failing tests; `results->text` renders
   every error and warning of a list of gate results. The body is the
   implementer's gate-denial formatter, moved here unchanged except that a
   nil `:gate` renders as `unknown` through `or`.
3. `components/agent/src/ai/miniforge/agent/reviewer/prompts.clj`:
   `build-review-prompt` passes `results->text` of the warnings and
   `has_gate_warnings` to the template, so the reviewer sees each warning's
   files and matching lines even when its message omits them. A
   stale-references message already lists both, so for that gate they
   appear twice, as they already do in the implementer's denials.
4. `components/agent/resources/prompts/reviewer.edn`: the user template's
   "Gate Warnings" section, between the Codex section and "Code to Review".
5. `components/phase-software-factory/src/ai/miniforge/phase_software_factory/implement_context.clj`:
   a new `prior-gate-warnings` returns the warnings implement's own gates
   raised on its previous attempt, whether they passed or denied it.
6. `components/phase-software-factory/src/ai/miniforge/phase_software_factory/implement.clj`:
   `build-implement-task` sets `:task/gate-warnings` from it.
7. `components/agent/src/ai/miniforge/agent/implementer/prompt.clj`:
   `format-gate-failures-section` is renamed `format-gate-results-section`
   and renders its entries through `gate-findings/results->text`, so a
   `{:gate :warnings}` entry renders as a denial does, with its files and
   lines. `task-sections` claims `:task/gate-warnings`, and `task->text`
   renders it after the earlier denials.
8. `components/repo-index/resources/config/repo-index/messages/en-US.edn`
   (the catalog the implementer prompt reads): the new section's header and
   intro.
9. Tests: the reviewer prompt renders the section before the code, renders
   a bare-message warning's files and matching lines, renders a nil gate as
   `unknown`, and omits the section without warnings; the review task
   carries implement's warnings; the implementer section is claimed,
   ordered and rendered with files and lines; a stored implement warning
   reaches the rendered implementer prompt and a verify warning does not.

## What this does not change

1. No gate's verdict. A warning still never denies.
2. The reviewer's verdict rules: only `:blocking` issues block.
3. Verify's and review's own gate warnings, which reach no agent, as before.

## Testing Plan

1. `clojure -M:dev:test` on `ai.miniforge.agent.reviewer.prompts-test`,
   `ai.miniforge.agent.implementer-task-sections-test`,
   `ai.miniforge.agent.implementer-gate-evidence-test`,
   `ai.miniforge.agent.implementer-test`,
   `ai.miniforge.phase-software-factory.review-gate-warnings-test`,
   `ai.miniforge.phase-software-factory.implement-test`,
   `ai.miniforge.phase-software-factory.review-behavior-addendum-test`,
   `ai.miniforge.phase-software-factory.implement-retry-test`,
   `ai.miniforge.phase-software-factory.review-artifact-resolution-test` and
   `ai.miniforge.phase-software-factory.review-repair-loop-test`: 173 tests,
   819 assertions, 0 failures, 0 errors. clj-kondo on the changed files:
   0 errors, 0 warnings.
2. After the stale-references split lands, a dogfood run whose change drops
   a keyword another file reads will show the section in the reviewer's
   prompt.

## Deployment Plan

Merges to main. No configuration change.

## Related Issues/PRs

1. #2789 (merged): moved `build-review-task` from `review.clj` to
   `review_task.clj`, which is where this PR adds the warnings.
2. #2639: the implementer sees earlier rounds' gate denials (the formatter
   this PR reuses).
3. #2705 and #2724: earlier stale-references fixes for keyword false
   denials.

## Checklist

1. [x] Tests added and passing.
2. [x] No gate verdict changes.
3. [x] PR doc added.
