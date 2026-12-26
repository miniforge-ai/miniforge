<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(agent): share the shed manifest, the prompt-size event and the window settings

## Overview

The planner and reviewer each kept their own copy of three pieces of
N12 §5 budgeting: the shed path's file manifest, the `:agent/prompt-size`
emitter, and the reading of their prompt EDN's window settings. This PR
moves all three into `agent.context-budget`, so the implementer can use
the same pieces next. The window settings are now checked against one
schema when each role's prompt namespace loads (rule 007). The planner's
two inline English bail messages move to the agent catalog.

## Motivation

1. The implementer is to be budgeted the same way (the next PR in this
   series). A third copy of the manifest and the emitter would make three
   near-identical copies of each.
2. `:prompt/context-window-reserve-tokens` and
   `:prompt/max-inline-window-fraction` were read with `get` and a
   default at each use. A bad value, such as a fraction of 2 or a reserve
   given as text, reached `assemble-within-budget`, which then treated it
   as 0 or 1.0 without saying so. Config-as-data (007) asks for a schema
   checked when the config loads.
3. The planner's bail messages were English literals in code, which the
   localization rule does not allow.

## Changes in Detail

1. `agent.context-budget` gains:
   1. `format-manifest`: one line per file with its path, its `:action`
      when it has one, and its size (`:lines`, else the characters of
      `:content`), under `manifest-header`. The header is prompt text for
      the model, so it is a constant here and not a catalog key; the
      catalog holds UI and log text.
   2. `emit-prompt-size!`, taking the role as an argument. The event's
      fields are unchanged. The reviewer's event now also carries
      `:prompt/inline-cap`, which only the planner's had.
   3. `WindowConfig`, a malli schema: a reserve that is a whole number of
      at least 0, and an inline cap between 0 and 1. `window-config` checks
      a role's prompt data against it, fills `default-reserve-tokens`
      (50,000) and `default-max-inline-fraction` (1.0), and throws on a bad
      value.
2. Planner:
   1. `planner.prompt/planner-window` holds planner.edn's settings,
      checked when the namespace loads. `planner.budget` and the planner's
      invoke function read the inline cap and the reserve from it.
   2. `format-existing-files-manifest` is gone; the shed path and the
      codex-pin fallback call `context-budget/format-manifest`.
   3. Its `emit-prompt-size!` copy is gone, as is the `event-stream`
      require it was the only user of.
   4. The two bail messages are `:planner/context-overflow-after-shed`
      and `:planner/context-overflow-nothing-to-shed`, with the same text.
3. Reviewer:
   1. `reviewer.prompts/reviewer-window` holds reviewer.edn's settings.
      The reviewer now passes its inline cap to the budget. reviewer.edn
      sets none, so the cap stays 1.0 and the reviewer's shedding does not
      change.
   2. `format-artifact-manifest` keeps its signature and lists through
      `format-manifest`; a file without an action still shows `unknown`.
      Code artifact files carry no `:lines`, so their size still shows in
      characters.
   3. `default-context-window-reserve-tokens` and its `emit-prompt-size!`
      copy are gone.
4. Prompt text that changes: the planner's shed manifest header was
   "_Bodies omitted ..."; it is now the reviewer's "_File bodies omitted
   ...", the one header both roles use.
5. Behavior change: the window settings are now checked when
   `planner.prompt` and `reviewer.prompts` load. Before, each invoke read
   them with `get` and a default, and `assemble-within-budget` treated a
   bad value as 0 for the reserve or 1.0 for the inline cap. A bad
   setting, such as a negative reserve, a fraction above 1 or a string,
   now stops startup with malli's error.
6. Not changed: `emit-prompt-size!` moved with its
   `(catch Exception _ nil)`, which keeps a failed publish from failing
   the turn. Rule 005 discourages catching to a value outside a
   boundary. A follow-up removes the catch if `es/publish!` returns data
   for every failure, or narrows it per rule 211 if something still
   throws, and tests the sink-failure path.

## Testing Plan

1. New `context_budget_roles_test.clj`:
   1. The manifest lists each file with its action and its lines, else its
      characters, under the header. No files give nil.
   2. `window-config` returns both settings, fills the defaults, and throws
      on a negative reserve, a fraction above 1, and a fraction as text.
   3. The planner and reviewer read their shipped settings: 50,000 and 0.5
      for the planner, 50,000 and 1.0 for the reviewer.
   4. `emit-prompt-size!` publishes one `:agent/prompt-size` event naming
      the role, with the catalog text and the budget's fields. Without a
      stream it publishes nothing.
2. New `planner_window_load_integration_test.clj` in projects/miniforge,
   since reloading a namespace took over 100 ms in the brick: an inline
   cap of 2 in planner.edn stops `planner.prompt` loading, a new reserve
   is read at load, and a reload from the shipped file restores 50,000 and
   0.5.
3. `planner_test`: a plan over the window bails before any model call
   with the catalog's message for each case, and the budget gets
   planner.edn's reserve of 50,000. One existing test now redefines
   `planner-window` instead of the prompt data.
4. `reviewer_test`, added in review: with `reviewer-window`'s cap set to
   0.5, a prompt over half the window but under it sheds and the budget
   reports a cap of 100 for a 200-token window. With the shipped 1.0 the
   same prompt is not shed and the cap is 200.
5. Run through the shared JVM lock: the two new namespaces with
   context-budget, planner, reviewer, reviewer.prompts, reviewer.window and
   reviewer.addendum tests. 91 tests, 546 assertions, 0 failures. The new
   brick tests take under 2 ms each. The reviewer case ran with the
   reviewer and context-budget-roles tests: 51 tests, 239
   assertions, 0 failures; its deftest takes under 50 ms.
6. Mutants, each written to disk, run, and restored. All 11 were killed:
   1. `window-config` ignoring the prompt data.
   2. `window-config` not checking it.
   3. The manifest dropping a file's action.
   4. The manifest preferring characters to lines.
   5. The emitter naming the planner for every role.
   6. The emitter never using the shed text.
   7. The planner's inline cap replaced by 1.0.
   8. The planner's reserve replaced by 0.
   9. The reviewer's manifest dropping `unknown` for a file without an
      action.
   10. The planner's two bail messages swapped.
   11. The reviewer's budget given 1.0 instead of its configured cap.
7. After the mutants were restored, each run had 0 failures. No test ran
   `gh`.
8. The planner's and reviewer's budget tests, which this PR changes, are
   renamed `test-the-plan-prompt-keeps-sheds-or-overflows-the-window` and
   `test-the-review-prompt-keeps-sheds-or-overflows-the-window`, and their
   descriptions take the "given … → …" form (testing/standards.mdc). Only
   names and descriptions changed; the planner and reviewer tests pass
   after the rename: 70 tests, 376 assertions, 0 failures.
9. clj-kondo: 0 errors and 0 warnings on the changed Clojure files.
   stratum-lint passes on them.

## Deployment Plan

No migration. planner.edn and reviewer.edn already satisfy the schema. A
deployment that layers its own prompt EDN with a bad window value now
fails at startup instead of running with a silent fallback.

## Related Issues/PRs

1. Part 1 of the implementer context-budget series: 2 wires the
   implementer, 3 budgets its submission retry and repair prompts, 4 moves
   `file-context/defaults` to config. A follow-up to this PR settles the
   emitter's catch.
2. N12 §5 defines the budget ladder.

## Checklist

1. One manifest formatter, one emitter and one window schema, used by the
   planner and the reviewer.
2. The window settings are checked when each role's prompt namespace
   loads.
3. No English literal is left in the planner's bail.
4. The reviewer's shedding and both roles' event fields are unchanged,
   apart from the added `:prompt/inline-cap`.
