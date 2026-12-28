<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# perf(lint): the lint gate does not start Java in a fresh checkout

**Branch:** `perf/lint-gate-without-java`
**Base:** `main`

## Overview

The `:lint` gate's two commands start through a small config of their own that
declares no dependencies. In a fresh checkout they started Java twice before
they could lint a file. Now they start none.

## Motivation

Each task of a run gets a fresh git worktree, and the gate runs
`bb lint:stratum-files` and `bb lint:kondo-files` in it. Two things started Java
there:

1. The workspace's `bb.edn` depends on `projects/bb-utils` by path. Babashka
   caches the resolved dependencies by the full path, so each worktree resolves
   them again, in a Java process.
2. `lint:stratum-files` starts the pinned stratum-lint with `bb -Sdeps`, which
   adds the workspace's `bb.edn` to it. That is a second set to resolve.

On a machine with nothing else to do this takes seconds. On the shared
development host every Java start waits its turn in a queue, and on 2026-12-25
jobs waited there for more than 30 minutes. The gate stops stratum-lint after
180 seconds and clj-kondo after 120. After three such stops the run ends (#3356).

The two tasks load only `tasks/` and the messages component, so they need
nothing resolved.

## Changes in Detail

| File | Change |
|------|--------|
| `tasks/lint/bb.edn` | New. The two tasks, with the source folders they load and no dependencies. |
| `.miniforge/config.edn` | Both commands name that config. |
| `tasks/stratum/tool.edn` | New, an empty config. stratum-lint starts with it in place of the workspace's `bb.edn`. |
| `tasks/stratum/policy.clj` | `command` passes that config and one fixed dependency root, `/`, so all checkouts share one cached result for the pinned revision. |

`bb lint:kondo-files`, `bb lint:stratum-files` and the pre-commit hook work as
before. They still resolve the workspace's dependencies.

The first stratum-lint of each pinned revision on a machine still starts Java
once.

## Testing Plan

1. `lint_gate_commands_test` runs each declared command with an empty dependency
   cache and a `java` that fails. Both start.
2. `stratum_wire_test`: the tool's command has the pinned revision, the empty
   config and an absolute root.
3. By hand, in fresh clones, counting Java starts while both commands lint one
   file: two per clone before, none after.
4. `bb test:stratum-lint-files` passes: 6 tests, 15 assertions.
5. With the old clj-kondo command, or with a relative root, a test fails.

## Deployment Plan

None. The gate reads its config at a task's base commit, so runs that start from
this commit or later use it.

## Related Issues/PRs

1. #3356 runs a linter that did not finish again, up to three times.

## Checklist

- [x] Adversarial review of the full diff
- [x] Rules review against `standards/miniforge`
- [x] Tests added, and each seen to fail on a breakage
