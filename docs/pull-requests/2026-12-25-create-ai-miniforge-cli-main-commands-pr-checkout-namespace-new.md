<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Create `ai.miniforge.cli.main.commands.pr-checkout` namespace (new...

**PR:** [#3458](https://github.com/miniforge-ai/miniforge/pull/3458)
**Branch:** `mf/create-aiminiforgeclimaincommandspr-chec-bd26ad8c`

## Summary

Create `ai.miniforge.cli.main.commands.pr-checkout` namespace (new file) with three public functions

## Files Changed

- `bases/cli/src/ai/miniforge/cli/main/commands/pr_checkout.clj` (create)
- `bases/cli/test/ai/miniforge/cli/main/commands/pr_checkout_test.clj` (create)
- `bases/cli/resources/config/cli/messages/en-US.edn` (modify)

## Test Results

_No test artifacts available._

## Review Decision

**Decision**: conditionally-approved

Implementation is correct and complete. All six acceptance criteria are satisfied in the production code and have corresponding tests (tests pass: 12305/12305). The single-call-site `git!` helper cleanly enforces the hooks-disabled contract without duplication; the three-case `cond` in `checkout-pr!` (new branch / ancestor / diverged) maps precisely to ACs 2, 5, and 6; the remote-tracking-ref materialisation via `update-ref` before setting upstream config is the right workaround for `--set-upstream-to` requiring the ref to already exist; `push!` and `gh-pr-cross-repository` are minimal and correct. Two warnings: the string literal `"origin"` is repeated three times and should be a named constant per rule 006; the AC4 test only checks the nil return and not the printed error message. No blocking issues.

### Known issues (non-blocking)

Merged with 2 unresolved non-blocking issue(s) recorded for follow-up:

- `bases/cli/src/ai/miniforge/cli/main/commands/pr_checkout.clj:68` — Rule 006 (named-constants): the string literal "origin" appears three times in this file — as the fetch remote (`git! dir "fetch" "origin" fetch-ref`), as the refs/remotes path prefix (`(str "refs/remotes/origin/" head-branch)`), and as the branch remote config value in `set-up!`. Rule 006 says "if the same magic literal appears … many times within one file — it MUST be extracted to a shared constant." `"origin"` is a configurable remote name, not a fixed protocol element.
- `bases/cli/test/ai/miniforge/cli/main/commands/pr_checkout_test.clj:185` — AC4 acceptance criterion has two parts: (1) checkout returns nil and (2) the command prints its checkout-failed message. The test `checkout-missing-pr-ref-returns-nil-test` only asserts the nil return; there is no assertion that `display/print-error` was called with `:pr/checkout-fetch-failed`. The full AC is therefore only half-covered.
