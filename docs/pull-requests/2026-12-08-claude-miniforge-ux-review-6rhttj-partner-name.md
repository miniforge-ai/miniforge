<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# chore: replace a partner's name in examples with neutral names

## Overview

Six files named a real organization as example data: the repo-dag
`create-dag` docstring and two rich comment blocks, plus three archived
specs and one deprecated build plan. They now use `example-infra` and
`github.com/example-org/...`. Two archived specs credited that
organization's cursor-rules repository for the Dewey layout; they now
say "an earlier cursor-rules repository".

## Motivation

The organization's data was used for testing during a possible
design-partner beta. It should not appear in the codebase as an
example, a placeholder, or an attribution. Git history still contains
the old text; this change does not rewrite history.

## Changes

| File | Change |
|------|--------|
| `components/repo-dag/src/ai/miniforge/repo_dag/interface.clj` | Docstring example and rich comment use neutral names |
| `components/repo-dag/src/ai/miniforge/repo_dag/core.clj` | Rich comment uses neutral names |
| `specs/archived/change-train.spec` | CLI example uses neutral names |
| `specs/archived/default-packs.spec`, `specs/archived/policy-pack.spec` | Attribution reworded |
| `specs/deprecated/BUILD_PLAN.md` | CLI example uses neutral names |

No runtime code reads any changed value: each Clojure change is inside
a docstring or a `(comment ...)` form.

## Testing

- `bb pre-commit` passes: commit budget, `poly check`, clj-kondo,
  smoke tests (388 tests, 0 failures) and the GraalVM check.
- Stratum-lint ran with `MINIFORGE_STRATUM_BUDGET_MODE=warn`.
  `repo_dag/core.clj` already uses 5 layers on main (SL003), and this
  change edits only its comment block. Splitting that namespace is out
  of scope here.
- `git grep -il <name>` returns no files.
