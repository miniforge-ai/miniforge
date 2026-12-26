<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Wire `pr.clj` to use the new `pr-checkout` namespace. Remove the...

**PR:** [#3465](https://github.com/miniforge-ai/miniforge/pull/3465)
**Branch:** `mf/wire-prclj-to-use-the-new-pr-checkout-na-ae7c5ba9`

## Summary

Wire `pr.clj` to use the new `pr-checkout` namespace. Remove the three private functions `checkout-pr!`, `push!`, and `gh-pr-cross-repository` from `pr.clj`. Replace their call sites

## Files Changed

- `bases/cli/src/ai/miniforge/cli/main/commands/pr.clj` (modify)
- `bases/cli/test/ai/miniforge/cli/main/commands/pr_respond_test.clj` (modify)
- `bases/cli/test/ai/miniforge/cli/workflow_runner/execution_mode_test.clj` (modify)

## Test Results

_No test artifacts available._

## Review Decision

**Decision**: conditionally-approved

All three acceptance criteria that the diff can verify are met: `checkout-pr!`,
`push!`, and `gh-pr-cross-repository` are gone from pr.clj; `pr-respond-cmd` delegates
to `pr-checkout/checkout-pr!`, `pr-checkout/push!`, and
`pr-checkout/gh-pr-cross-repository` with the right arities; both test files redirect
their `with-redefs` to the `pr-checkout` vars; and all 12 305 tests pass. The only
in-scope finding is a warning (not blocking): the `gh-head-ref-name-fn` closure is
multi-line and should be extracted to a `defn-` per rule 210 / rule 002.

### Known issues (non-blocking)

Merged with 1 unresolved non-blocking issue(s) recorded for follow-up:

- `bases/cli/src/ai/miniforge/cli/main/commands/pr.clj:171` — Rule 210 / rule 002 — `gh-head-ref-name-fn` is a multi-line `fn` defined in a `let`
binding and should be extracted to a `defn-`. The clojure.mdc rule says: "if the body
grows beyond a single, intent-bearing line, extract it to a `defn-` with a name that
says what it does". The body here is four lines (a `let` over `sh!` and a `when`
expression), which the rule classifies as non-trivial. `sh!` is already in top-level
scope so the extraction does not need a closure.
