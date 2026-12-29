<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): a checkout with submodules is not one task's tree

## Overview

The one-task check (`dag-one-task/verified-tree?`) now answers no for a checkout whose index holds a submodule, before
any other probe runs. Such a run keeps its checks on the combined tree.

## Motivation

1. The check decides whether the landed tree is the one a single task's checks already ran on. When it answers yes,
   the run skips its own checks on the combined tree. For a checkout with submodules it now always answers no.

## Changes in Detail

1. `dag-one-task/gitlink-args` lists the checkout's own index with modes (`git ls-files --stage`), without opening a
   submodule. `has-gitlink?` is true when it holds a mode 160000 entry.
2. `verified-tree?` runs that probe right after the environment check and answers no for a gitlink, or when the probe
   cannot answer. The status, index, replacement-ref and phase probes run only after it.
3. `index-args` keeps `--recurse-submodules`: listing runs no program a config names, and the implement phase's
   `capsule-head` and `host-head` read it through `checkout/index-args`, so an edit hidden inside a submodule still
   counts there.

## Testing

1. `dag-one-task-test`: the probes run in order, the gitlink probe first, each bounded and with hooks off. A gitlink in
   the index answers no and no other probe starts. A gitlink probe that times out, exits non-zero or cannot start
   counts as no. Each probe gets only the time left before the run's deadline.
2. Project rows in `dag-combined-output-integration-test`, with real git:
   1. A checked-out submodule: the work lands unmarked (529 ms).
   2. A submodule in the index that is not checked out, its directory empty as a clone leaves it: the work lands
      unmarked (449 ms).
   3. A checkout without submodules is still marked (`one-task-work-is-marked-test`).
   4. A hidden edit to the checkout's own file still leaves the work unmarked.
3. Project rows in `implement-context-source-integration-test`, with real git: a file inside a submodule marked
   assume-unchanged and changed gives no commit from `capsule-head` (385 ms) or from `host-head` (374 ms).
4. `dag-one-task-test`, `dag-one-task-config-test`, `dag-combined-output-integration-test`,
   `dag-combined-output-deadline-integration-test`, `dag-delivered-run-test` and
   `implement-context-source-integration-test`: 73 tests, 347 assertions, 0 failures.
5. Four mutants, each killed: no gitlink check, the gitlink check after the status probe, the wrong mode in
   `has-gitlink?`, and `index-args` without `--recurse-submodules`.
6. The new rows start git processes and take 374 ms or more, so they are under `projects/miniforge/test`.

## Size

128 reportable lines in two commits, under the 600-line budget.

## Checklist

- [x] A checkout with a submodule answers no before any recursive probe
- [x] A checkout without one is still checked as before
- [x] Each behaviour change has a test, and a mutant each test kills
