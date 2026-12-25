<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# chore(work): the policy-gate-compiler spec's `:format` runs declared formatters

## Overview

`work/policy-gate-compiler.spec.edn` (tier blocker) still bound the `:format`
capability to cljfmt. The operator chose to declare formatters in config, as
linters already are (#2807 re-scoped `:lint` the same way). The spec now has
`:format` run the formatters a repository declares as `:format/formatters` in
`.miniforge/config.edn`, and names no tool. It changes no code.

## Motivation

An agent picking up the spec as written would hard-code cljfmt in the `:format`
capability. This repository does not run cljfmt anywhere: `bb pre-commit`
formats only Markdown (`fmt:md`, markdownlint). Nothing formats Clojure
automatically either. Implement's LSP `:format` gate has a `:repair` that
formats written files, but its `:check` always passes and nothing in production
calls `gate/repair-gate`. A repository in another language would get a
capability that cannot check its files.

## Changes in Detail

1. **`work/policy-gate-compiler.spec.edn`**
   - Title: "Report declared-linter findings per finding, and run declared
     formatters for `:format`".
   - The header's "What remains" says `:format` runs no formatter, and a
     repository has no way to declare one.
   - GROUP 2's `:format` bullet:
     - `:format` runs the formatters declared as `:format/formatters`, over
       the file a rule's artifact names, and never names a tool.
     - A declared formatter has the shape of a `:lint/linters` entry. Its
       `:command` only checks: it exits nonzero for an unformatted file and
       never rewrites one.
     - The declaration is read and run with gate `:lint`'s code
       (`gate.lint.declaration`, `gate.lint.command`, `gate.lint.base`)
       keyed on `:format/formatters`, not a second runner.
     - A formatter that exits nonzero reports the named file as one finding
       carrying its output; one that exits 0 reports none.
     - No formatter declared passes, unless `:format/required? true`: then no
       declared formatter, or none covering the named file, is a violation.
     - The declared formatters replace the `:format-check-fn` and
       `:artifact/formatted-content` contract.
   - Out of scope adds running the declared formatters as an implement gate
     or in a fixing mode.
   - Constraints:
     - The declared-tool exception covers `:format` and its formatters.
     - The tool-gate constraint names gate `:lint`'s runner over the declared
       formatters instead of cljfmt.
     - "Never hard-code a linter" now covers formatters.
     - New: a declared formatter's `:command` never rewrites a file.
   - Acceptance criteria:
     - The cljfmt criterion becomes one for a declared formatter, over an
       unformatted and a formatted file.
     - New: no formatter declared passes, unless `:format/required? true`.
     - The determinism and missing-tool criteria now name `:format` and
       formatters.
   - The rationale says `:format` runs no formatter a repository can declare.
2. **`work/themes.edn`**: the `:policy-enforcement` completion criterion no
   longer binds `:format` to cljfmt. `:lint` and `:format` run the linters and
   formatters the repository declares.
3. **`work/QUEUE.md`**: regenerated with `bb work:queue` for the new title.

N4 needs no change. Its §3.1.1 declared-tool exception (v0.10.0-draft, #3241)
covers any tool a repository declares; `:lint/linters` is its example.

## Testing Plan

- The spec and `work/themes.edn` read as EDN, and `bb work:queue` lists the
  spec under `policy-enforcement` with its new title.
- Claims checked against the repository:
  - `gate.lint.declaration`'s `Linter` schema is the closed map `:id`,
    `:extensions`, `:command`, `:timeout-ms`, `:max-runs`.
  - `:lint/required? true` denies a change with no linter declared, or with a
    file no declared linter covers.
  - `gate.lint.base` handles findings the base commit already reports.
  - `gate.capabilities.format/check-format` reads only an injected
    `:format-check-fn` or `:artifact/formatted-content`, and nothing outside
    its tests supplies either.
  - Implement's default gates include `:format`, the LSP gate. Its
    `check-format` always passes, and its `repair-format` runs only through
    `gate/repair-gate`, which nothing in `components/*/src` or `bases/*/src`
    calls.
  - No `bb` task or `tasks/` script runs cljfmt.
  - N4 §3.1.1's exception covers "a tool that the repository declares".

## Deployment Plan

Merges to main. Work specs only; nothing runs differently.

## Related Issues/PRs

- #2807: re-scoped this spec's `:lint` to the declared linters.
- #3241: N4 §3.1.1's declared-tool exception.

## Checklist

- [x] Every factual claim checked against the repository
- [x] `work/QUEUE.md` regenerated
- [x] PR doc
