<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor: split the reviewer agent into namespaces of at most three strata

## Overview

`components/agent/src/ai/miniforge/agent/reviewer.clj` (859 lines, 7 strata)
is split into itself plus five new namespaces under `reviewer/`, each with at
most three strata. The code is moved, not rewritten. Behavior is unchanged.
Six private defs become public because their callers now sit in another
namespace.

## Motivation

The pre-commit stratum gate (`lint/stratum-staged`, rule 210, SL003) fails
any commit that touches a file over the 3-stratum budget. `reviewer.clj` was
at 7, so no fix to the reviewer agent could be committed.

The change waiting on this: when the reviewer's LLM output cannot be parsed
into a review, even after the enumeration retry, the review phase should end
with the `:review/reviewer-failed` verdict (infrastructure retry) rather than
a synthesized `:rejected` review that converges to `:exhausted`. That fix
edits `create-reviewer`, so it is the follow-up PR.

## Changes in Detail

1. Namespaces, under `components/agent/src/ai/miniforge/agent/`:

   | Namespace | Holds | Strata |
   |---|---|---|
   | `reviewer` | `create-reviewer`, the prompt-budget helpers, the multi-session fan-out (`invoke-reviewer-sessions`) and the enumeration retry across sessions | 3 |
   | `reviewer.session` | one reviewer LLM call inside a read-only artifact session, and the native-tool disallow list | 3 |
   | `reviewer.window` | whether a system prompt and user prompt fit the effective context window, and the longest fitting prefix | 3 |
   | `reviewer.addendum` | the session system prompts: one per review, or one per chunk of an overflowing policy/knowledge addendum | 3 |
   | `reviewer.decision` | the severity order of review decisions and the strongest of several | 2 |
   | `reviewer.combine` | merging split sessions' parsed reviews and normalized LLM results into one | 2 |

2. Made public because a caller is now in another namespace:
   `window/fits-effective-window?`, `window/max-fitting-prefix-length`,
   `addendum/review-session-systems`, `decision/strongest-review-decision`,
   `combine/combine-normalized-review-results`, and
   `session/invoke-reviewer-with-system`.
3. Callers point at the new namespaces, with no re-export shims:
   `reviewer_test.clj` (combine and session vars) and
   `tool_policy_test.clj` (the reviewer disallow list).
4. Comments: the two blocks of "moved to … (PR-X decomposition)" notes in
   `reviewer.clj` are dropped. They described past PRs, not the code.
5. New tests for code that had none at its old site:
   `reviewer/window_test.clj`, `reviewer/addendum_test.clj`,
   `reviewer/decision_test.clj`.

Five commits, each under the 200-line commit budget. `reviewer.clj` stays
over the stratum budget until the last one, so commits 1, 2 and 4 ran the
stratum gate with `MINIFORGE_STRATUM_BUDGET_MODE=warn`. The last commit runs
it in the default blocking mode and passes.

## Testing Plan

1. Behavior-neutral check. Every top-level `def`/`defn`/`defn-` of `main`'s
   `reviewer.clj` was compared with every one in the six files, parsed with
   edamame. Metadata was stripped, the five new aliases were normalized away,
   and `defn-` was read as `defn`. Result: 24 defs before, 24 after, all 24
   identical, none added or removed. The rich `(comment …)` block is
   byte-identical.
2. stratum-lint: every changed file passes; the six namespaces sit at 2 or 3
   strata.
3. clj-kondo: no warnings on the changed files.
4. The agent component test suite and the phase-software-factory `review*`
   test namespaces pass.

## Deployment Plan

None. `ai.miniforge.agent.reviewer/create-reviewer` keeps its name and
signature; nothing outside the agent component names the moved vars.

## Known gaps

Pre-existing in the moved code, left as-is to keep this PR a move:

1. Split-session prompts glue the addendum to the base prompt.
   `review-session-systems` builds each split session's system prompt as
   `(str base-system chunk)`. The base reviewer prompt ends with
   "…inside a ```clojure code block." and no newline, and `addendum-units`
   strips the addendum's leading blank lines. The first split session
   therefore reads "…code block.## Policy Rules — Required Behaviors", and
   later sessions get their rules with no section heading. Only the
   over-budget split path is affected. `addendum_test.clj` does not pin the
   glued text.
2. Raw English prose in `combine-parsed-reviews` ("Split reviewer
   sessions:", "Review completed.", and others), which rule 050 would route
   through the message catalog.
3. `combine-normalized-review-results` builds its result map by hand
   (`{:success true :success? true …}`), which rule 003 would route through
   a constructor.
4. `planner.clj`, `reviewer/gates.clj` and `reviewer/issues.clj` are still
   over the stratum budget.

## Related Issues/PRs

Step 1 of 2. Next: a reviewer parse failure after the enumeration retry
ends the review phase with `:review/reviewer-failed`.

## Checklist

- [x] Six namespaces, each at most 3 strata
- [x] Callers updated, no shims
- [x] Behavior-neutral check
- [x] Tests added for moved code that had none
- [x] Tests pass
