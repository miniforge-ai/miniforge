<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# chore(work): the policy-gate-compiler spec runs declared formatters and check-only commands

## Overview

`work/policy-gate-compiler.spec.edn` (tier blocker) still bound the `:format`
capability to cljfmt. The operator chose to declare formatters in config, as
linters already are (#2807 re-scoped `:lint` the same way). The spec now has
`:format` run the formatters a repository declares as `:format/formatters` in
`.miniforge/config.edn`, and names no tool.

The spec's capabilities also must not rewrite the checkout (N4 §3.1.1), but
this repository's declared stratum-lint command runs `--fix`. The operator
chose a check-only command: a declared entry may name a `:check-command`, which
the capabilities run in place of `:command`. The PR changes no code.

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
     repository has no way to declare one. It now lists stratum-lint among
     this repo's linters, and says gate `:lint` runs each linter's
     `:command`, which may rewrite files (stratum-lint's runs `--fix`).
   - New GROUP 2 bullet, `:check-command`:
     - A declared linter may name a `:check-command`, an argv that only
       checks. It joins `gate.lint.declaration`'s `Linter` schema as optional.
     - The `:lint` and `:format` capabilities run `:check-command` when an
       entry declares one, else `:command`. Gate `:lint` in implement and
       verify keeps running `:command`, which may fix.
     - An entry whose `:command` rewrites files must declare one. This repo's
       stratum-lint entry declares one that runs stratum-lint's check
       without `--fix` (`stratum/run-check-step!`, through a new bb task).
   - GROUP 2's `:format` bullet:
     - `:format` runs the formatters declared as `:format/formatters`, over
       the file a rule's artifact names, and never names a tool.
     - A declared formatter has the shape of a `:lint/linters` entry. The
       command the capability runs (`:check-command`, else `:command`) only
       checks: it exits nonzero for an unformatted file and never rewrites
       one.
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
     - New: the command a capability runs (`:check-command`, else
       `:command`) never rewrites a file, and an entry whose `:command`
       rewrites files declares a `:check-command`.
   - Acceptance criteria:
     - The cljfmt criterion becomes one for a declared formatter, over an
       unformatted and a formatted file.
     - New: no formatter declared passes, unless `:format/required? true`.
     - New: a `:capability :lint` rule over a file stratum-lint would fix
       reports the finding and leaves the file unchanged, while gate `:lint`
       still runs the `--fix` command.
     - The determinism and missing-tool criteria now name `:format` and
       formatters.
   - The rationale says `:format` runs no formatter a repository can declare.
   - Scope adds `bb.edn` and `tasks`, for the check-only stratum-lint task.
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
  - `.miniforge/config.edn` declares stratum-lint (`bb lint:stratum-files`)
    and clj-kondo (`bb lint:kondo-files`).
  - `stratum/lint-files!` runs `run-fix-step!` (`--fix`, which rewrites the
    given files) and then `run-check-step!`. No bb task runs
    `run-check-step!` alone today.
  - `lint/kondo-files` builds its cache in a temp directory from
    `fs/create-temp-dir` and deletes it afterwards, so clj-kondo's entry
    already writes nothing in the checkout.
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
