<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# docs(guidelines): say what pre-commit runs; nothing runs cljfmt

## Overview

`docs/development-guidelines.md`, in its Enforcement section, listed under Pre-commit Hooks: "Formatting (cljfmt for
Clojure, markdownlint for docs)". Nothing in the repository runs cljfmt. This PR replaces the list with the steps
`bb pre-commit` runs, and states that no pre-commit step or CI job runs cljfmt or another Clojure code formatter. It
also removes `bb lint:fix` from the doc's "When Linting Fails" example: `bb.edn` has no such task. It changes no
code.

**Base branch**: `main`. **Depends on**: nothing.

## Motivation

A contributor reading the Enforcement section expects pre-commit to format their Clojure. It does not, so
unformatted Clojure passes the hook while the contributor believes it was formatted. `CONTRIBUTING.md` was
corrected the same way in #3411; this file still made the claim.

## Changes in Detail

1. **`docs/development-guidelines.md`, Enforcement section, Pre-commit Hooks.** The list now follows the order of
   `bb pre-commit`'s `:depends`:
   - New: commit size budget (`bb commit-budget`).
   - Structural checks (`bb poly:check`): unchanged, moved up.
   - Linting now names `bb lint:clj` and says errors fail the commit and warnings do not.
   - The cljfmt bullet is replaced by two bullets, worded after `CONTRIBUTING.md`: stratified layout
     (`bb lint:stratum`), which also says what fails the commit, and Markdown formatting (`bb fmt:md`).
   - Smoke tests and GraalVM/Babashka checks: unchanged.
   - A closing paragraph: no pre-commit step or CI job runs cljfmt or another Clojure code formatter. In a workflow
     run, the implement phase's `:format` gate runs only the formatters a repository declares, and this repository
     declares none. It links to `docs/configuration.md`, "Repository linters and formatters".
2. **`docs/development-guidelines.md`, Pre-commit Validation, "When Linting Fails".** The example offered
   "Option 1: Auto-fix" with `$ bb lint:fix`. `bb.edn` defines no `lint:fix` task, and no task fixes clj-kondo
   findings. The example now says to fix the findings in the editor.

The request for this PR said the `:format` gate runs "in governed workflow runs". It runs in local-mode runs too:
`check-format` needs only an executor or a worktree path, and `assemble-initial-context` sets
`:execution/worktree-path` in every mode. The doc says "in a workflow run".

## Testing Plan

Documentation only. Each claim in the changed lines, checked against the repository at this PR's base (`7b3c5d1`):

| Claim | Checked in |
|-------|------------|
| `bb pre-commit` runs `commit-budget poly:check lint:clj lint:stratum fmt:md test:precommit test:graalvm` | `bb.edn`, `pre-commit` `:depends` |
| `bb commit-budget` is a commit size budget | `bb.edn` `commit-budget` `:doc`; `tasks/commit_budget.clj` |
| `bb lint:clj` runs clj-kondo over staged Clojure and EDN files | `tasks/lint.clj` `clj-staged`: staged `.clj`, `.cljs`, `.cljc`, `.edn`, minus `.clj-kondo/` and `*.pack.edn` |
| clj-kondo errors fail the commit, warnings do not | `tasks/lint.clj` `clj-staged`: exits only on clj-kondo exit 3 (errors); exit 2 (warnings) passes |
| `bb lint:stratum` runs `stratum-lint --fix` on fully staged `.clj`/`.cljc` files, regroups defs under regenerated Layer headings, re-stages | `tasks/lint.clj` `stratum-staged`; `tasks/stratum.clj` `autofix-and-restage!` (`run-fix-step!`, `restage!`, `post-fix-lint!`) |
| A finding `--fix` cannot resolve fails the commit | `tasks/stratum.clj` `run-fix-step!` (exit 1 on parse failure or cycle) and `post-fix-lint!` (fails unless `MINIFORGE_STRATUM_BUDGET_MODE=warn`) |
| `bb fmt:md` wraps long prose lines in staged Markdown (except under `test-resources/` or `fixtures/`), then runs `markdownlint --fix` | `tasks/fmt.clj` `md-staged`: `fmt-wrap/wrap-md-file!`, then `markdownlint --fix`, then `git add` |
| Smoke tests and GraalVM/Babashka checks | `bb.edn` `test:precommit`, `test:graalvm` |
| No pre-commit step or CI job runs cljfmt or another Clojure code formatter | `git grep -n -i cljfmt`: only docs, PR docs, a work spec, a reviewer test fixture string; none in `bb.edn`, `tasks/`, `.github/`, `.githooks/`. `.githooks/pre-commit` runs plainspeak (prose), an email check and `bb pre-commit`. `grep -rn -i -E "cljfmt\|zprint\|cljstyle\|clojure-lsp\|fmt\|--fix" .github/workflows/` finds only `bb fmt:md:all` (Markdown, `continue-on-error`). `git grep` finds no `zprint`, `cljstyle` or clojure-lsp formatting in `bb.edn`, `tasks/`, `.github/`, `.githooks/` |
| The implement phase's `:format` gate runs only repository-declared `:format/formatters` | `components/gate/src/ai/miniforge/gate/format/check.clj` `check-format`; `components/gate/src/ai/miniforge/gate/format.clj`; `components/phase-software-factory/resources/config/phase/defaults.edn` (implement `:gates` include `:format`) |
| This repository declares no formatter | `.miniforge/config.edn`: only `:lint/linters` |
| The gate runs in workflow runs generally, not governed only | `check-format` runs given `:execution/execute-fn` or `:execution/worktree-path`; `ai.miniforge.workflow.runner-preparation` `assemble-initial-context` sets `:execution/worktree-path` in every mode and `:execution/execute-fn` only when governed |
| The `configuration.md` anchor exists | `docs/configuration.md` heading "Repository linters and formatters"; its configuration-sources list links the same anchor |
| No `bb lint:fix` task exists | `bb.edn` lint and fmt tasks: `lint:clj`, `lint:clj:all`, `lint:kondo-files`, `lint:stratum`, `lint:stratum-files`, `lint:malli-types`, `lint:malli-types:check`, `fmt:md`, `fmt:md:all` |
| No task fixes clj-kondo findings | `git grep -n -i -E "clean-ns\|clojure-lsp\|kondo.*fix" -- bb.edn tasks .github .githooks` finds no fixer |

The rest of `docs/development-guidelines.md` was read for other cljfmt or formatting claims. "mixes multiple concerns
(validation + execution + formatting)" in Questions is about function design, not tooling; nothing else names a
formatter.

- `markdownlint` passes on both changed files.
- `bb pre-commit` passes on the staged change.

## Deployment Plan

Merges to main. Documentation only; nothing runs differently.

## Related Issues/PRs

- #3411: the same correction in `CONTRIBUTING.md`.
- Follow-up candidates, not in this PR:
  - `standards/miniforge/workflows/pre-commit-discipline.mdc` (dewey 715, in `miniforge-standards`) says the hook
    runs the "full test suite via `bb pre-commit`". `bb pre-commit` runs the curated smoke set; the full suite runs
    in CI.
  - Whether to add a Clojure formatter, to `bb pre-commit` or as a declared `:format/formatters` entry, is an
    operator decision.

## Checklist

- [x] Every factual claim checked against the repository
- [x] Rest of the file checked for other formatter claims
- [x] markdownlint clean
- [x] `bb pre-commit` passes (no `--no-verify`)
- [x] PR doc
- [ ] CI green
- [ ] Copilot review addressed
