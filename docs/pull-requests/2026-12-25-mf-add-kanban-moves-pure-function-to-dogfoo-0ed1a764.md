<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(tasks): bb dogfood starts when only spec moves are uncommitted

**Branch:** `mf/add-kanban-moves-pure-function-to-dogfoo-0ed1a764`
**Base:** `main`

## Overview

`bb dogfood`, `bb dogfood:check` and `bb dogfood:dry-run` accept a checkout
whose only tracked changes are spec files that an earlier run moved, and print
which ones still need a commit.

## Motivation

`bb dogfood` refuses to start when a tracked file differs from HEAD. Every run
of a spec under `work/` causes that: the CLI moves the spec to
`work/in-progress/` and then to `work/done/` or `work/failed/` without git. The
checkout is left with the tracked file deleted and an untracked copy in the new
folder, so the next run needs a manual commit or restore first.

## Changes in Detail

| File | Change |
|------|--------|
| `tasks/dogfood_env.clj` | `kanban-moves`, a pure function, returns the deleted paths when every tracked change is a spec move, `[]` when there are no changes, and nil otherwise. `uncommitted-moves` replaces `git-clean?`: it runs the two `git diff` commands and calls `kanban-moves`. |
| `tasks/dogfood.clj` | `:git-clean` is true unless `uncommitted-moves` is nil. `run`, `check` and `dry-run` name the moves in one line. |
| `tasks/config/bb-tasks/messages/system.edn` | The text of that line. |
| `work/done/dogfood-kanban-clean.spec.edn` | The spec, filed as done. |

A move is an unstaged deletion of a path under `work/` whose file name exists
in `work/in-progress/`, `work/done/` or `work/failed/`. A staged change, a
modification or a deletion elsewhere still fails the check.

Miniforge wrote the first version from the spec. Review changed these points:

1. `git diff` failing read as a clean tree. It now fails the check, as it did
   before this PR.
2. Git quotes a path such as `work/café.spec.edn` in its line output, so that
   move was refused. The diffs are now read with `-z`, which quotes nothing.
   `kanban-moves` therefore takes [status path] pairs, not the lines the spec
   describes.
3. `git-clean?` returned a map, which is true wherever it is tested. The
   function is now `uncommitted-moves`, whose value is the moves or nil.
4. `run` printed the moves twice when another check failed, since it then runs
   `check`.
5. The first version dropped `^:integration` from an existing test and moved an
   unrelated heading into the message catalog. Both are back as they were.

## Testing Plan

1. `dogfood-env-test`: a deleted spec with a copy in a kanban folder, and a
   failed spec that is being run again, are moves. A deletion with no copy, a
   modification, any staged change and a deletion outside `work/` are not.
   `uncommitted-moves` is tested with a stub for git: both diffs, an accented
   file name, and git failing on either diff.
2. `dogfood-env-test` also compares `kanban-folders` with the folders the CLI
   moves specs to, since the task repeats them.
3. `dogfood-test`, new: `:git-clean` for a clean tree, for spec moves and for
   any other change; every check stays true or false; the printed line.
4. The dogfood and task-message tests pass under Babashka: 24 tests, 116
   assertions. CI runs `bb test:dev` on the JVM.
5. Fourteen breakages of the two task files were each run against
   `dogfood-env-test` and `dogfood-test`, and each fails at least one test.
6. By hand: `bb dogfood:check` in the checkout that this spec's own run left
   behind fails `git-clean` with main's tasks and passes with these, naming
   `work/dogfood-kanban-clean.spec.edn`. In a new repository, moves of specs
   whose names hold an accent, a quote or a tab are all recognized.

## Deployment Plan

None. The tasks run from the checkout.

## Related Issues/PRs

1. #3296 committed a move like this one by hand.

## Checklist

- [x] Tests added
- [x] Each breakage fails a test
- [x] New text comes from the message catalog
