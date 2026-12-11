<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): stale-references denies a removed def'd name and warns on a removed keyword

## Overview

The `:stale-references` gate now splits its findings by kind:

1. A removed function or var name that a file outside the change still
   references stays an error, and the gate fails.
2. A removed keyword that a file outside the change still uses becomes a
   warning, and the gate passes. The warning names the files and lines, as
   the error did, and asks whoever reads it to check whether each file reads
   the value the change stopped producing.

Detection is unchanged: the same tokens, the same consumer scope, the same
files and lines. Only the verdict for keywords changes.

## Motivation

The operator asked what this gate protects, whether it earns its denials,
and whether a simpler rule would do. The record from the Linux dogfood loop:

1. One denial is confirmed true, in run 39:
   `:control-plane/agent-discovered` was still read in
   `tui_views/subscription.clj`.
2. False denials recur, in runs 5, 14, 16, 30, 45, 50 and 54 among others.
   Each one recorded with its tokens was on a keyword: `:anomaly/message`,
   docstring examples such as `:subprocess/spawn`, `:workflow/id`, `:data`,
   `:message` and `:config/key`.
3. The false denials started the longest failure chains. In run 54 the
   implementer dodged one with no-op edits to four files outside its task.
   Policy findings on those files followed, and three rounds later the
   implementer had rewritten two governed-mode security refusals.
4. At least six fixes have gone into the gate, among them #2633, #2680,
   #2705 and #2724, and each one narrowed what counts for keywords.

A def'd name belongs to a namespace, and the gate finds its callers through
the namespace's importers, so its search is precise. A keyword has no owner
a text search can see. The gate cannot tell whether a file's `:message` or
`:config/key` is the producer's key or a same-name key of another map. Each
keyword rule moved errors between false denials and missed cases. The
reviewer sees the diff and can make that call, so keyword findings now go to
the reviewer as warnings. #2796, merged, passes implement's gate warnings
to the reviewer and to the implementer's next attempt.

## How this PR was made

1. Collected the gate's denials from the dogfood findings and sorted them
   by token kind and by whether a file really read the removed value.
2. Checked what else catches each kind: a removed function still called
   breaks loading, which the tests catch when anything loads the caller; a
   renamed key is caught only by a test of the reader or by the reviewer.
3. Split the gate's findings by token kind in
   `check-stale-references`, and updated the tests: keyword cases now
   expect a passing result with the finding under `:warnings`, and
   no-finding cases expect exactly `{:passed? true}`, so a stray warning
   fails them.

## Changes in Detail

1. `components/gate/src/ai/miniforge/gate/stale_references.clj`: a new
   `keyword-token?` tells a keyword token from a def'd name;
   `token-referenced?` uses it in place of its inline check.
2. `components/gate/src/ai/miniforge/gate/stale_references/check.clj`:
   `check-stale-references` builds its findings as before, then returns the
   def'd-name findings as `:errors` (failing) and the keyword findings as
   `:warnings`. With only keyword findings it passes. A new private
   `stale-message` builds each finding's message, which for a keyword uses
   the new `:stale-references/stale-keyword` text. The namespace docstring
   states the split.
3. `components/gate/resources/config/gate/messages/en-US.edn`: the gate
   description names both verdicts, and the new
   `:stale-references/stale-keyword` message asks the reader to check each
   file.
4. Tests in `components/gate/test/ai/miniforge/gate/`: keyword cases assert
   a passing result with the finding under `:warnings` (and the tests named
   "fails" or "denies" for a keyword are renamed "warns"); no-finding cases
   assert `{:passed? true}`; the base-commit test asserts the warning when
   the base falls back to HEAD; a new test removes a def and a key in one
   change and gets one error and one warning.

## What this does not change

1. Which tokens count as removed, and which files are searched for them.
2. Changed files are still left out of the search. A no-op edit to a file
   that calls a removed function still clears that file (finding 98).
   Counting changed callers would deny a caller that was correctly updated
   after a function moved to another namespace of the same component, so it
   is left for a separate decision. Keyword denials, the ones agents dodged
   this way, are gone.
3. A function moved between namespaces of one component, with callers
   reaching it through the interface, is still reported as removed when a
   caller outside the component calls a same-named function. The dogfood
   record has no such denial.

## Testing Plan

1. `clojure -M:dev:test` on `ai.miniforge.gate.stale-references-test`,
   `-scope-test`, `-prose-test`, `-produced-test` and
   `ai.miniforge.gate.decide-test`: 61 tests, 320 assertions, 0 failures,
   0 errors. clj-kondo on the changed files: 0 errors, 0 warnings.
2. The repair-demonstration bench maps the
   `miniforge/gate/stale-references` mechanism to this gate's verdict
   (`mechanism-gate-map.edn`). Its keyword traps (rs1, rt1 to rt3, ru1,
   ru3d) will now record the gate as allowing, with the finding in the
   warnings. That is the intended change.

## Deployment Plan

This PR needs #2796, which has merged. No configuration change.

## Related Issues/PRs

1. Depends on #2796 (merged), which passes implement's gate warnings to
   the reviewer and implementer. Without it, a keyword warning would reach
   no agent.
2. #2794 (merged) changed `import-needles` in `stale_references.clj`, next
   to the `keyword-token?` this PR adds. This PR is rebased on it. The one
   conflict was in `stale_references_test.clj`, where both PRs add tests
   after the same test; both sets are kept.
3. #2633, #2680, #2705, #2724: earlier stale-references fixes for keyword
   false denials.

## Checklist

1. [x] Tests updated and passing.
2. [x] Detection unchanged; only the keyword verdict changes.
3. [x] PR doc added.
