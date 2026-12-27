<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# docs(contributing): say what formats code; nothing runs cljfmt

## Overview

`CONTRIBUTING.md` listed "**cljfmt** for formatting (automatic via pre-commit)". Nothing in the repository runs
cljfmt. This PR replaces the line with what pre-commit rewrites: Markdown through `bb fmt:md`, and the stratified
layout of Clojure files through `bb lint:stratum`. It states that no pre-commit step or CI job runs cljfmt or another
Clojure code formatter. It changes no code.

**Base branch**: `main`. **Depends on**: nothing.

## Motivation

A contributor reading the line expects pre-commit to format their Clojure. It does not, so unformatted Clojure
commits pass the hook while the contributor believes it was formatted.

## Changes in Detail

1. **`CONTRIBUTING.md`**, Code Style section:
   - The cljfmt bullet becomes a markdownlint bullet: `bb pre-commit` runs `bb fmt:md`, which wraps long prose lines
     in staged Markdown files (except under `test-resources/` or `fixtures/`) and then runs `markdownlint --fix` on
     them.
   - New stratum-lint bullet: `bb pre-commit` runs `bb lint:stratum`, which regroups the defs of fully staged `.clj`
     and `.cljc` files under regenerated Layer headings (`stratum-lint --fix`, then re-staged). The request for this
     PR said only `fmt:md` formats; `lint:stratum` also rewrites staged Clojure, so the doc names it.
   - The closing paragraph adds: no pre-commit step or CI job runs cljfmt or another Clojure code formatter.

The doc does not name the implement phase's `:format` gate as a Clojure formatter. The request for this PR
proposed that, but the gate formats nothing in a workflow run today:

- `components/phase-software-factory/resources/config/phase/defaults.edn` lists `:format` in the implement phase's
  `:gates`.
- `ai.miniforge.workflow.execution-transition` runs phase gates with `gate/check-gates`, which calls each gate's
  `:check` only.
- `ai.miniforge.gate.format/check-format` always returns success; it only lists the files a format-capable LSP tool
  matches.
- `repair-format`, the function that formats through clojure-lsp, is reachable only through
  `gate/repair-gate`, and no source outside the tests calls `repair-gate`.

Making the gate format files is a code change for a separate PR. Until then, `CONTRIBUTING.md` names no Clojure
code formatter.

## Testing Plan

Documentation only. Claims checked against the repository at this PR's base:

- `bb.edn`: `pre-commit` depends on
  `commit-budget poly:check lint:clj lint:stratum fmt:md test:precommit test:graalvm`. Of these, `fmt:md` and
  `lint:stratum` rewrite staged files.
- `tasks/fmt.clj` `md-staged`: staged `.md` files, minus paths with a `test-resources/` or `fixtures/` segment, are
  wrapped by `fmt-wrap/wrap-md-file!` (120 columns) and then passed to `markdownlint --fix`.
- `tasks/lint.clj` `stratum-staged`: staged `.clj` and `.cljc` files (outside `.clj-kondo/`) with no unstaged
  changes go through `stratum/autofix-and-restage!`; files with unstaged changes are only checked.
- `git grep -n -i cljfmt -- bb.edn tasks .github .githooks` finds nothing. `.githooks/` holds only `pre-commit`,
  which runs plainspeak (a prose linter) and `bb pre-commit`. No workflow under `.github/workflows/` mentions
  cljfmt, clojure-lsp, zprint or cljstyle.
- `markdownlint` passes on both changed files.
- `bb pre-commit` passes. This clone has no git hooks installed (`bb bootstrap` installs them only for
  `@miniforge.ai` authors), so it was run by hand on the staged change before committing.

## Deployment Plan

Merges to main. Documentation only; nothing runs differently.

## Related Issues/PRs

- Follow-up candidates, not in this PR:
  - `docs/development-guidelines.md` (Enforcement section) also lists "cljfmt for Clojure" under pre-commit hooks.
  - Make the implement phase's `:format` gate format the files it lists.
  - Or add a cljfmt step to `bb pre-commit`.

## Checklist

- [x] Every factual claim checked against the repository
- [x] markdownlint clean
- [x] PR doc
