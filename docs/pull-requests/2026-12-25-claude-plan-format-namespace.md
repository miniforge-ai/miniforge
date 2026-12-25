<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(cli): plan file formats get their own namespace

## Overview

`plan_executor.clj` held two things: the conversion of a DAG file
(`{:dag-id ...}`) to a plan (`{:plan/id ...}`), and `execute-plan`, which
runs a plan. The conversion is a chain three layers deep
(`deterministic-uuid` → `normalize-dag-task` → `normalize-dag-to-plan`),
and `execute-plan` sits above it, so the file has 4 layers against
rule 210's limit of 3.

The conversion moves unchanged to a new namespace,
`ai.miniforge.cli.main.commands.plan-format`. `plan_executor.clj` keeps
`build-execution-workflow` and `execute-plan`, which calls the moved
functions through their new namespace, and drops to 2 layers.

## Motivation

The pre-commit stratum lint rejects a commit that touches a file over
the layer limit, whether or not the commit added a layer. Any change to
`execute-plan` was blocked until this file was split. A follow-up PR
needs to change `execute-plan`.

## Changes in Detail

| File | Change |
|------|--------|
| `cli/main/commands/plan_format.clj` (new) | `deterministic-uuid`, `detect-plan-format`, `plan-task-passthrough-keys`, `normalize-dag-task` and `normalize-dag-to-plan`, each identical to its form on main. |
| `cli/main/commands/plan_executor.clj` | Requires `plan-format` and calls `plan-format/detect-plan-format` and `plan-format/normalize-dag-to-plan`. `execute-plan` is now in Layer 1. The `java.util.UUID` import goes with `deterministic-uuid`. |
| `cli/main/commands/plan_format_test.clj` | Renamed from `plan_executor_test.clj`, since its tests cover the moved conversion. Only its own namespace name and the namespace its `sut` alias names change. |

## Testing Plan

- Each moved form was compared with its form on main and is identical.
  In `execute-plan` only the stratum label and the two calls' namespace
  change.
- `plan-format-test`, `plan-executor-pipeline-test`, `run-test`, and
  the other cli test namespaces that call `execute-plan`
  (`run-exit-code-test`, `main-parse-errors-test`,
  `host-only-paths-test`, `runner-control-wiring-test`) pass: 26 tests,
  110 assertions.
- clj-kondo reports nothing on the changed files, and
  `bb lint:stratum-files` leaves them unchanged.

This is a pure restructuring with no behaviour change (rule 716); the
existing tests cover the moved functions under their new namespace.

## Deployment Plan

None. No behaviour changes.

## Related Issues/PRs

- A follow-up adds `miniforge run --no-pr`, which changes
  `execute-plan`; it depends on this PR.

## Checklist

- [x] Apache 2.0 header on the new namespace
- [x] Each moved form identical to its form on main
- [x] `bb lint:stratum-files` leaves the changed files unchanged
- [x] clj-kondo clean on changed files
- [x] cli tests of the moved and changed functions pass
