<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(tasks): stratum-staged's docstring says every staged file is fixed

## Overview

`tasks/lint.clj`'s `stratum-staged` docstring said files without Layer
headings are ignored, so unannotated namespaces pass untouched. The gate
does not do that: it runs `stratum-lint --fix` on every staged `.clj`
and `.cljc` file, and `--fix` gives a file with no headings its
headings. The docstring now says so. No code changes.

## Motivation

The gate's history shows which of the two is intended:

1. PR #1447 added the gate as a plain check, with no `--fix`. Then the
   sentence was true: stratum-lint's check finds layers from headings,
   so a file with none has nothing to check and passes.
2. PR #1459 changed the gate to autofix and re-stage, as Wave 0 of
   `work/stratum-lint-baseline-2026-07-24.md`, and kept the sentence.
   That plan calls the skipping of files without headings "a documented
   limitation, not a pass", so covering them was the aim.
3. `fix-source` in stratum-lint has never skipped such files. At the
   pin #1447 used (7ca43db), at the first commit (35c25a4) and at today's
   pin (ccde3a1), it infers strata from the reference graph and returns
   the source unchanged only when the file has no defs.

So the behaviour is the intended one and the docstring is stale. Taking
the docstring at its word costs real work: a file staged without
headings comes back with them, and the post-fix check then fails the
commit when the file is over the layer budget. In the header work
(`fix/clojure-source-headers`), four `.clj` files without headings were
rewritten this way when only their header was meant to change.

## Changes in Detail

| File | Change |
|------|--------|
| `tasks/lint.clj` | `stratum-staged`'s docstring: every staged file is fixed, with headings or without, and the post-fix check holds it to the layer budget. |

## Testing Plan

Documentation only. Each claim was checked against the code:

1. `stratum-staged` passes every staged `.clj` and `.cljc` file outside
   `.clj-kondo/` with no unstaged changes to
   `stratum/autofix-and-restage!`, which runs `--fix`, re-stages, and
   runs `post-fix-lint!`.
2. `post-fix-lint!` fails the commit on a finding left after the fix
   unless `MINIFORGE_STRATUM_BUDGET_MODE=warn`.
3. stratum-lint's `fix-source` at 7ca43db, 35c25a4 and ccde3a1 has no
   case for a file without headings; `(empty? levels)` returns the
   source unchanged only for a file with no defs.
4. `bb lint:stratum-files`, which runs the same `--fix`, rewrote four
   `.clj` files without headings during the header work.
5. The commit's own pre-commit hook lints and autofixes this file.

## Deployment Plan

None.

## Related Issues/PRs

1. PR #1447: the gate, check only.
2. PR #1459: the gate's autofix.
3. `fix/clojure-source-headers`: the header PR whose four `.clj` files
   without headings wait for a namespace split.

## Checklist

1. [x] No code changes.
2. [x] Each claim checked against the code.
