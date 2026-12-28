<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(bb-tasks): SL003 output says autofix resets hand-set layer labels

## Overview

`bb lint:stratum-files`, the command the `:lint` gate runs, now prints an
explanation above stratum-lint's findings when its check fails, as the
pre-commit path already did. The explanation now says why relabelling cannot
clear SL003 and what does: moving definitions to another namespace.

## Motivation

In a dogfood run, the `:lint` gate denied an implementer's change to a view
file that used five layers. Three rounds in a row, the implementer set the
file's `:stratum` labels to 0, 1 and 2 by hand and reported that SL003 would
now pass. Each time `--fix` recomputed the labels from the call chain before
the check ran (the denial's `rewrote <file>` line), the same SL003 came back,
and after the third round the implement guard ended the task.

Stratum-lint's own line says "split the namespace or extract a component",
but nothing said that the labels are derived, so editing them looked like a
fix. The gate passes the command's output to the implementer verbatim, so the
explanation belongs in that output.

Checked against the pinned stratum-lint:

- A four-definition call chain with every definition hand-labelled 0 comes
  back from `--fix` labelled 0, 1, 2 and 3, regrouped under Layer headings,
  and fails SL003.
- Moving the lower two definitions into another namespace clears it: calls
  into another namespace add no layers.
- A function that only reads a same-file `def` constant is labelled one layer
  above it, so the message says "uses", not "calls".

## Changes in detail

| File | Change |
|------|--------|
| `tasks/stratum.clj` | `run-check-step!` prints `Error:` and `:stratum/findings-remain` above the output when stratum-lint exits 1 with findings printed (other exits are tool errors); its docstring says the gate hands this output to the implementer |
| `tasks/config/bb-tasks/messages/system.edn` | `:stratum/findings-remain` says that autofix computes each `:stratum` from the same-file definitions it uses, so changing the labels cannot clear SL003, and names the split |
| `tasks/stratum_lint_files_test.clj` | The over-budget case checks that the explanation is printed; the fixable case checks that a passing run prints none |

`post-fix-lint!`, the pre-commit path, already printed this message under
`Error:` or `Warning:`; it now prints the new text.

## Testing plan

- `bb test:stratum-lint-files`: 5 tests, 11 assertions, 0 failures.
- With the `tasks/stratum.clj` change reverted, the over-budget test fails on
  the new assertion.
- clj-kondo reports 0 errors and 0 warnings on the changed files, and the
  stratum-lint check passes on both changed Clojure files.
- `bb test:stratum-lint-files` fetches the private stratum-lint repository,
  so CI does not run it.

## Deployment plan

No migration. A run whose base includes this change sees the explanation in
its `:lint` denials.

## Related

- [miniforge-ai/miniforge#2831](https://github.com/miniforge-ai/miniforge/pull/2831)
  put stratum-lint in the `:lint` gate through `bb lint:stratum-files`.

## Checklist

- [x] Tests ship with the code (rule 716)
- [x] Commit under 200 reportable lines; PR under 600
- [x] Stratum lint and clj-kondo clean on the changed files
