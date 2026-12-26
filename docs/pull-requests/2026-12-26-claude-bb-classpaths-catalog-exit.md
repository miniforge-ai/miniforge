<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor: the classpath check's report lines come from a message catalog

## Overview

`bb check:bb-classpaths` prints its two report lines from a message catalog instead of
string literals. The text is unchanged. A check that a signal ended now makes the task exit
with that check's own code, such as 137, instead of 1.

## Motivation

PR 3472 turns the classpath check into a lint gate and adds report lines of its own. With
these two parts it was over the 600-line PR budget. Both parts stand alone, so they come
first, and PR 3472 then stays under the budget without an override.

The exit code matters to a caller that has to tell a load failure from a check that never
finished. Before, the task exited with 1 in both cases. Only the printed line showed the
killed check's code.

## Layer

Infrastructure: the `bb-task-classpath` component.

## Changes in Detail

1. `resources/config/bb-task-classpath/messages/system.edn` is new. It holds
   `:log/entry-namespaces-loaded` and `:log/entry-namespaces-failed`, with the text that
   `check-all!` printed before.
2. `messages.clj` is new: the component's `system` translator, as other components have.
3. `core/check-all!` prints both lines through `msg/system`.
4. `core/exit-code` is new. It returns 0 when every task's entry namespaces load. When a
   check exited with 128 or more, which is a signal, it returns the highest such exit.
   Otherwise it returns 1, also for an exit below zero, which Windows gives for a crashed
   process. `check-all!` returns it, and the `bb.edn` task exits with it.
5. The component's `deps.edn` adds `resources` to its paths and `messages` to its deps, as
   other components that use the catalog do. The `bb-utils` project already includes
   `messages`. The root `deps.edn` alias that lists the component's `src` also lists its
   `resources`.

## Testing Plan

- `core-test/exit-code-test`: 0 when every task loads, and 1 for a load failure or an exit
  below zero. One check killed and another that failed to load gives the signal exit.
- The existing `core-test` tests pass unchanged.
- The report text: `check-all!` ran on main and on this branch with the same `bb.edn`. One
  task loads, and one requires a namespace that does not exist. Both printed the same output
  and returned 1.
- `bb check:bb-classpaths` on this branch loads all 9 tasks and exits 0, with Babashka
  1.13.229 and a `java` that refuses to start.
- clj-kondo and stratum-lint report nothing on the changed files.

## Deployment Plan

None. The callers in CI and the Copilot setup step check only for a nonzero exit, which is
unchanged.

## Related Issues/PRs

- PR 3472: the lint gate for the classpath check, which builds on this.
- PR 3510: raises the minimum Babashka version, which PR 3472 also needs.

## Checklist

- [x] Report text unchanged
- [x] Exit-code change described
- [x] Tests added for the new function
- [x] clj-kondo and stratum-lint clean
- [x] Under the 200-line commit budget
