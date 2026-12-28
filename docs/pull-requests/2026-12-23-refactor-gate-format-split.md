<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(gate): split the format gate into namespaces within the layer budget

## Overview

`gate/format.clj` uses 8 layers, over the budget of 3 (rule 210, SL003). The pre-commit stratum lint refuses any
commit that changes it, and its autofix cannot clear SL003. This PR splits it so it can be changed. It moves code
only; no behavior changes.

The governed-mode work needs this: a governed run's format check must stop reading the host worktree's
`.miniforge/tools` (item 8 of #3265's Known Limits 10). That change goes in a later PR, stacked on #3280.

## Layer

Domain: one gate's code, moved between namespaces. Depends on nothing open.

## Motivation

A change to the format gate cannot be committed until the file fits the layer budget.

## Changes in Detail

1. New `gate.format.tools`: `file-matches-format-pattern?`, `create-registry`, `format-capable-tools`,
   `stop-registry-lsps!`, `tool-matches-file?`, `get-or-create-tool-registry`, `registry-context` and
   `format-tool-for-file`. 3 layers.
2. New `gate.format.text-edits`: `field`, `line-start-offsets`, `position->offset` and `text-edit->span`. 3
   layers.
3. New `gate.format.file-write`: `apply-text-edits` and `apply-format-result!`. 2 layers.
4. `gate.format` keeps `formattable-file?`, `format-single-file`, `check-format`, `repair-format`, the
   `get-gate :format` method and the registration, calling the three namespaces. 3 layers.
5. A function another namespace now calls is public (`defn`); the rest stay private. Each function's body,
   docstring and comments are as they were, apart from namespace prefixes on the calls that moved. Each new
   namespace ends with an empty Rich Comment block.

## Behavior Changes

None. `check-format` and `repair-format` are the only public functions of `gate.format`, as before, and the gate
registers the same way.

## Known Limits

1. The three new namespaces add public functions. Only `gate.format` and `gate.format.file-write` call them; the
   gate's interface does not expose them.

## Testing Plan

### Checks

1. Each moved form's text was compared with the original by script. After removing namespace prefixes, the
   `defn`/`defn-` choice and the stratum tag, all 20 top-level forms after `ns` match (18 functions, the
   `get-gate :format` method and the `register-gate!` call), and none is added or missing. A fresh reviewer's
   own script agreed.
2. `bb lint:stratum-files` passes for all four files; `clj-kondo` reports no errors or warnings.
3. On the JVM, `gate.format-test` and `gate.interface-test`: 35 tests, 93 assertions, 0 failures.
4. Under babashka, the same namespaces fail the same 4 repair tests on this branch as on main; CI runs them on the
   JVM.

## Size

`bb pr-budget`: 272/600.

## Deployment Plan

None; code moves only.

## Related Issues/PRs

1. #3265: Known Limits 10, item 8, the format gate.
2. #3280: the stack the governed format change will go on, after this merges into main.

## Checklist

1. [x] Code moves only; every moved form matches the original (Checks 1).
2. [x] Every file is within the layer budget.
3. [x] The existing tests pass on the JVM.
