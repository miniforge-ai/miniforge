<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(gate): delete the :format gate's unreachable LSP formatting

## Overview

The implement phase's `:format` gate has never formatted a file. This PR deletes its clojure-lsp code: the repair
that formatted files, the check's listing of files an LSP tool could format, and the three helper namespaces behind
them. The gate stays registered in the implement phase's default gates and passes, as it always did.

This is the first of two PRs. The second makes `:format` run the formatter commands a repository declares in
`.miniforge/config.edn`, as `:lint` runs declared linters. A repository that declares none is left unformatted.

- **Base branch:** `main`
- **Depends on:** nothing

## Motivation

The trace, on `main`:

- A workflow run checks a phase's gates in `ai.miniforge.workflow.execution-transition` with `gate/check-gates`,
  which calls each gate's `:check` only.
- `check-format` always returned `response/success`, with the changed files a format-capable LSP tool config matches.
  No code reads that list.
- `repair-format` formatted files through clojure-lsp. Only `gate/repair-gate` calls a gate's `:repair`, and no
  production code calls `gate/repair-gate`. The other production callers of the gate API do not reach it either:
  the PR fix loop (`pr-lifecycle` `fix-loop`) checks `[:syntax :no-secrets]`, and phase-opsv governance evaluation
  calls `check-gates`.
- The repair was unreachable from its creation in #501. #2091 later gave it atomic writes.
- To build the unused list, `check-format` loaded a tool registry on every implement-phase gate run. It read the
  built-in tool configs, `~/.miniforge/tools`, and `.miniforge/tools` under the worktree path (the process directory
  when the context has none).

The operator chose repository-declared formatter commands over making the LSP path run, because:

- In this repository, cljfmt 0.13.0 with default settings (the formatter clojure-lsp formats with) flags 1371 of 4759
  Clojure files under `components/` and `bases/`.
- Defaults mis-indent project macros such as `anomaly/let-ok`.
- The `:clojure` capsule image (`Dockerfile.task-runner-clojure`) has no clojure-lsp, so governed runs could not
  format through it.

## Changes in Detail

| File | Change |
|------|--------|
| `components/gate/src/ai/miniforge/gate/format.clj` | `check-format` returns `(response/success {})`. The gate declares `:repair nil`, as `:lint` does. `repair-format`, `format-single-file` and `formattable-file?` are deleted. |
| `components/gate/src/ai/miniforge/gate/format/tools.clj`, `file_write.clj`, `text_edits.clj` | Deleted. Only `format.clj` used them. |
| `components/gate/deps.edn` | Drops `ai.miniforge/tool-registry`: only the deleted namespaces required it. |
| `components/gate/resources/config/gate/messages/en-US.edn` | `:format/description` says the gate formats nothing. `:format/formattable-count` is deleted. |
| `components/gate/test/ai/miniforge/gate/format_test.clj` | `check-format-reports-formattable-files`, the five `repair-format-*` tests and a listing `testing` block are deleted. `test-format-gate-formats-nothing` pins the new behavior. |
| `components/gate/test/ai/miniforge/gate/decide_test.clj`, `components/gate/src/ai/miniforge/gate/result.clj` | A fixture and a REPL example used `(response/success {:formattable-files []})`; both now use `(response/success {})`. |
| `components/gate/src/ai/miniforge/gate/capabilities/format.clj` | The `:format` capability's docstring said the gate repairs through LSP; it now says the gate runs no formatter. |

### Behavior changes

- `check-format`'s `:output` and `:artifact` were `{:formattable-files [...] :message "N file(s) support LSP
  formatting"}`. Both are now `{}`. `execution-transition` reads a gate result's verdict, errors and warnings only.
- `check-format` no longer loads a tool registry or reads tool configs.
- `gate/repair-gate :format` returns the no-repair failure instead of formatting through clojure-lsp. Nothing outside
  the tests called it.

### Left unchanged

- **tool-registry.** After this PR nothing outside the component requires its namespaces.
  - Its resources (`tools/lsp/*.edn`, `lsp-registry.edn`) still serve the `lsp-mcp-bridge` base through the
    classpath.
  - N1 §2.31 specifies a Tool Registry that pack capabilities resolve against, and N10 names the `tool-registry`
    component as the registry it extends.
  - This PR keeps the component. Wiring a consumer or deleting it is a separate decision.
- **The `:format` policy capability** (`gate.capabilities.format`) is a separate, pure check of supplied formatted
  content. Only its docstring changes.
- **Specs.** No normative spec describes the `:format` gate.

## Testing Plan

- `test-format-gate-formats-nothing` fails on `main` on both assertions: the check's output there is the listing, and
  the registered gate's `:repair` is `repair-format`. Both pass on this branch.
- The gate brick's 41 test namespaces, plus the implement-phase and phase-registry tests that name `:format`, pass
  under `LC_ALL=C.UTF-8`: 480 tests, 2081 assertions.
  - Under this container's POSIX locale, three tests over a non-ASCII file name (`no-secrets-test`,
    `stale-references-test`) fail. They fail the same way on `main`.
- `bb pre-commit` passed for each commit, run by hand: this clone has no git hooks installed.
- `poly check`: no new warnings.

## Deployment Plan

None. No configuration or data changes. Revert the PR to restore the LSP code.

## Related Issues/PRs

- #501: created the `:format` gate.
- #2091: atomic writes for `repair-format`.
- #2376: `gate/passed?` accepts `response/success`; its regression tests stay.
- #3411: `CONTRIBUTING.md` no longer claims a Clojure formatter runs.
- Follow-up: `:format` runs repository-declared formatters.

## Checklist

- [x] Dead code deleted in the change that made it unreachable
- [x] New behavior pinned by a test that fails on `main`
- [x] `bb pre-commit` passes (no `--no-verify`)
- [x] Every applicable rule in `standards/miniforge/` read and checked
- [x] Adversarial review: happy-path trace through `execution-transition`, the PR fix loop and phase-opsv
- [ ] CI green
- [ ] Copilot review addressed
