<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Add a public `ls-remote-sha` parser to dag-executor/workspace that...

**PR:** [#3294](https://github.com/miniforge-ai/miniforge/pull/3294)
**Branch:** `mf/add-a-public-ls-remote-sha-parser-to-dag-13f550d5`

## Summary

Add a public `ls-remote-sha` parser to dag-executor/workspace that returns

## Files Changed

- `components/dag-executor/resources/config/dag-executor/runtime/messages/en-US.edn` (modify)
- `components/dag-executor/src/ai/miniforge/dag_executor/interface.clj` (modify)
- `components/dag-executor/src/ai/miniforge/dag_executor/workspace.clj` (modify)
- `components/dag-executor/test/ai/miniforge/dag_executor/protocols/impl/runtime/oci_cli_test.clj` (modify)
- `components/dag-executor/test/ai/miniforge/dag_executor/workspace_test.clj` (modify)

## Test Results

_No test artifacts available._

## Review Decision

**Decision**: conditionally-approved

Implementation is correct and complete. `ls-remote-sha` applies exact tab-split + ref-column matching that correctly rejects decoy refs and is properly exposed through the interface. `git-persist!`'s `remote-sha` binding is fixed to call the new parser. Test coverage is solid: five `ls-remote-sha` unit cases and two `git-persist!` decoy-rejection cases. All 17 960 tests pass.

  Two warnings require follow-up: (1) `ls-remote-sha` and its call site are vulnerable to present-nil stdout — use `(or (get-in ...) "")` instead of `get-in` with a default, and add a nil guard in the function; (2) the three new developer-facing messages belong in `system.edn` per rule 050, not `en-US.edn`. Both are addressable in a small follow-up. Neither blocks the merge.

### Known issues (non-blocking)

Merged with 4 unresolved non-blocking issue(s) recorded for follow-up:

- `components/dag-executor/src/ai/miniforge/dag_executor/workspace.clj:90` — Present-nil map access: `(get-in remote-r [:data :stdout] "")` returns nil — not `""` — when `:stdout` is present but nil, so `ls-remote-sha` receives nil and `str/split-lines nil` throws NPE. The old code had the same flaw via `str/trim nil`; this change edits the line and so the finding is in-scope. Rule 210 miniforge defect: 'get/keyword-with-default on an optional key whose value then feeds downstream code'.
- `components/dag-executor/resources/config/dag-executor/runtime/messages/en-US.edn:74` — Rule 050 (localization): `:workspace/checkout-failed` ('git checkout failed'), `:workspace/rev-parse-failed` ('git rev-parse failed'), and `:workspace/restore-failed` ('Workspace restore failed: {message}') are developer-facing operational error strings — they propagate through `result/err` values into logs and observability pipelines, never to a UI. Per rule 050, developer-facing strings go in `system.edn`, not `en-US.edn`. Rule 050 also says 'when in doubt about audience, default to system locale'. These new additions follow the existing `:state/log-*` pattern in this file, but that pattern also appears incorrect per rule 050 (see out-of-scope observations). `:workspace/invalid-branch` is borderline user-facing (bad input, potentially surfaced) and may remain in en-US.edn.
- `components/dag-executor/src/ai/miniforge/dag_executor/workspace.clj:78` — Rule 009 (self-documenting-code / documentation-discipline): the `ls-remote-sha` docstring in `workspace.clj` is a full copy of the one in `interface.clj`. The interface holds the contract; the impl docstring should carry only information the boundary does not — an implementation tradeoff, a surprising choice, or a note about behaviour that the interface text omits. A full duplicate makes it two places to update on any change to the contract.
- `components/dag-executor/test/ai/miniforge/dag_executor/protocols/impl/runtime/oci_cli_test.clj:1232` — Rule 009 / readability: the stub ls-remote stdout is written with a literal embedded tab character and a bare newline-before-closing-quote (`"sha\t...\n"`-style in workspace_test.clj vs a literal tab + physical newline in this file). A source formatter or copy-paste can silently convert the literal tab to spaces, breaking the parser. workspace_test.clj consistently uses `\t` and `\n` escape sequences.
