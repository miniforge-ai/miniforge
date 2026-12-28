<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: remove layer headings that stratum-lint does not read

## Overview

Four files on main carry a separator line shaped like a layer heading but
labelled with a letter suffix: `Layer 3b`, `Layer 7b` or `Layer 2b: ...`.
stratum-lint reads only an integer layer, so to the linter each of these lines
is a plain comment. Every def under them is `^{:stratum 0}`, so the label is
also false by rule 210 ("The heading must be true").

This PR removes those four lines. Each section keeps the plain `;;` comment
that already names it, so no description is lost. The reliability interface's
namespace docstring listed Layers 0 to 4, but all 40 of its defs are
`^{:stratum 0}` aliases of the namespaces that implement them; the docstring now
says that.

## Motivation

The `:lint` gate runs `bb lint:stratum-files`, which runs `stratum-lint --fix`
on the files a task changed and rewrites them. In a dogfood run, a task added
two functions to the reliability interface under a new `Layer 1` heading. The
reviewer blocked the change because the file then read Layer 0, Layer 3b,
Layer 1, which is not monotonic by rule 210. The agent moved the new block
above `Layer 3b`, as asked. `--fix` then moved it back: it sees no heading at
`Layer 3b`, so the defs under it join Layer 0 and the new Layer 1 goes last.
The reviewer blocked the same order again, and the task ended on the
review-repair non-convergence guard.

With the false heading gone, the same file reads Layer 0, Layer 1 before and
after `--fix`, so the reviewer and the gate agree.

## How this PR was made

The run's final interface file was linted with stratum-lint at the pinned
commit (`ccde3a1`), with and without `--fix`. A probe file with a real
Layer 1 to Layer 0 regression gave SL002, which confirmed the invocation. The
agent's order (0, 1, 3b) became 0, 3b, 1 under `--fix`; without the `Layer 3b`
line, it stayed 0, 1.

A search of main for headings of the form `Layer <n><letter>` found six files.
Two are left out:

- `pr-sync/core.clj` already fails SL003 with 8 layers, so it needs a
  namespace split, not a heading edit.
- `automation-edge-correlator/schema.clj` is not at a `--fix` fixed point
  today, so touching it would bring 22 lines of regrouping into this PR.

## Changes in Detail

| File | Change |
|------|--------|
| `reliability/interface.clj` | Remove the `Layer 3b` line. The docstring's Layer 0 to 4 list becomes one sentence: every def here is a Layer 0 alias of a var in an implementing namespace. |
| `evidence-bundle/interface.clj` | Remove the `Layer 7b` line. |
| `agent/test/.../implementer_test.clj` | Remove the `Layer 3b` line. |
| `phase-software-factory/test/.../implement_test.clj` | `Layer 2b: Stream watchdog stall classification` becomes the plain comment `;; Stream watchdog stall classification`. |

No code changes. Only comment lines and one docstring change.

## Testing Plan

- stratum-lint at `ccde3a1` exits 0 on all four files.
- `stratum-lint --fix` leaves all four files byte-for-byte unchanged.
- clj-kondo reports 0 errors and 0 warnings on all four files.
- Every def in `reliability/interface.clj` was read as a form and checked to
  be a namespaced symbol alias (40 of 40).

## Deployment Plan

None.

## Related Issues/PRs

- `bb lint:stratum-files` (the `:lint` gate's stratum check) runs `--fix`
  before its check.
- Follow-ups: split `pr-sync/core.clj`; bring
  `automation-edge-correlator/schema.clj` to a `--fix` fixed point.

## Checklist

- [x] Apache 2.0 headers unchanged on edited sources
- [x] stratum-lint clean, and `--fix` makes no change
- [x] clj-kondo clean on changed files
- [x] No behaviour change
