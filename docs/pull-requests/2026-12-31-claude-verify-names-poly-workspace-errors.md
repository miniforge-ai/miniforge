<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(verify): name the workspace errors of a run that failed outside any test

## Overview

When the Polylith workspace has errors, `poly test` prints them and runs no
test. verify's summary of such a run said only that it failed outside any
test, so the implementer had no cause to act on. The summary now lists each
workspace error, without its colors.

## Motivation

A dogfood task added a component to `policy-pack`'s `deps.edn`. Three projects
include `policy-pack` but not the new component, so poly 0.2.21 printed one
error for each project and ran no test:

```text
  Error 107: Missing components in the data-foundry project for these interfaces: tree-sitter-bridge
```

`bb test` went on to run 209 development tests. None failed, and it exited 1.
verify's summary was the exit-code line alone. It said the command exited
with code 1 but no test in its output failed, so the run failed outside any
test. It
names compile errors (#2803), but it reads only the compiler's `Syntax error
... at (file:line:col).` form. Nothing read the Error 107 lines, and the
task's last round ended on that summary.

Poly numbers its errors from 101 and its warnings from 201. Warnings stop no
test, so verify reads only the errors.

## Changes in Detail

| File | Change |
|------|--------|
| `components/phase-software-factory/src/ai/miniforge/phase_software_factory/verify/workspace_error.clj` | New. `listed` returns each `Error 1NN:` line in the output, its colors removed with `runner-tally/plain-text`, at most `max-workspace-errors` of them |
| `components/phase-software-factory/src/ai/miniforge/phase_software_factory/verify/output_config.clj` | `workspace-error-pattern`, `max-workspace-errors` (5), and `uncounted-error-listings`, the order and heading of the error lists in the summary |
| `components/phase-software-factory/src/ai/miniforge/phase_software_factory/verify/output.clj` | `uncounted-exit-result` takes the output and reads both compile and workspace errors from it. `uncounted-exit-message` lists each kind under its heading, workspace errors first |
| `components/phase-software-factory/src/ai/miniforge/phase_software_factory/verify.clj` | A `:workspace-errors?` metric. Like `:compile-errors?`, it marks the summary as test output, so the summary is never read as a rate limit or a timeout |
| `components/phase-software-factory/resources/config/phase/messages/en-US.edn` | `:verify/workspace-errors`, the heading |
| `components/phase-software-factory/test/ai/miniforge/phase_software_factory/verify_failure_modes_test.clj` | Poly's colored output for two projects that lack a component, with a warning between. A test that the summary names both errors and no warning, and one that a summary naming a `rate-limit` interface still sends the run back to implement |
| `docs/pull-requests/2026-12-31-claude-verify-names-poly-workspace-errors.md` | This doc |

`workspace-error/listed` lives in its own namespace because `uncounted-exit-result`
is in `output.clj`'s Layer 0. A helper in the same file would push it, and
the functions above it, one layer up.

## Testing Plan

- [x] `verify-failure-modes-test`, `verify-test-runners-test` and `verify-test`:
  56 tests, 801 assertions, 0 failures.
- [x] The new test with main's `output.clj`: 2 failures. The summary names no
  error, and the message does not contain the interface.
- [x] The new test with main's `verify.clj`: 1 failure. With no
  `:workspace-errors?` metric, the summary that names `rate-limit` is read as
  a rate limit.
- [x] The real `bb test` output above, parsed with exit code 1. The run is
  uncounted and its 209 development tests are counted. The summary lists the
  3 Error 107 lines.
- [x] clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files`: no findings.
  cljfmt: no changes.

## Deployment Plan

None.

## Related Issues/PRs

The compile-error list this change extends came from #2803.

## Checklist

- [x] Tests ship with the change, and fail on main's code
- [x] New message in the catalog, beside `:verify/compile-errors`
- [x] No new layer in a changed file
