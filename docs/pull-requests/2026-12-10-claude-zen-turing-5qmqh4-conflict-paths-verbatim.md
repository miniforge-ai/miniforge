<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(merge-resolution): conflict-path producers keep paths verbatim

## Overview

Two functions list the paths a merge left conflicted, and both feed
`:merge/conflicts` in the resolver's conflict input:

- `workflow.dag-merge-exec/enumerate-conflicts` (DAG multi-parent merge)
  runs `git ls-files --unmerged`.
- `pr-lifecycle.conflict-resolution/extract-conflict-paths` (spec §6.4
  PR hook) runs `git diff --name-only --diff-filter=U`.

Neither passed `-z`. Without it git C-quotes a path that holds a byte
above 0x7F, a double quote, a backslash or a control character:
`src/say "hi".txt` comes out as `"src/say \"hi\".txt"`, quotes included.
No file in the worktree has that name. Both producers now pass `-z` and
split on NUL, so every path names its file.

## Layer

Domain (workflow and pr-lifecycle component internals). Base branch:
`main`.

## Depends on

Nothing. The follow-up that makes the merge-resolution curator scan only
the merge's conflicted files depends on this PR (see Motivation).

## Motivation

Today a quoted path costs the resolution agent that file's content: the
prompt builder reads each conflicted path and skips one it cannot open.
The curator still scans the whole worktree, so markers left in that
file are found and the loop fails closed.

The follow-up scopes the curator to the merge's conflicted paths,
because a whole-tree scan reports tracked files whose lines only look
like markers (the `====` banner in
`components/web-dashboard/resources/public/js/htmx-ws.js` makes every
merge of this repo end in `:curator/recurring-conflict`). Scoped to a
quoted path, `git grep` matches no file, finds no markers, and the
curator reports the conflict resolved. The resolver would then commit
the markers. The producers must emit verbatim paths before the scan is
scoped.

## Changes in Detail

### Commit 1: move the PR hook's git plumbing (no behavior change)

`pr-lifecycle/conflict_resolution.clj` uses four layers on main
(stratum-lint reports SL003 at `resolve-pr-conflicts!`), so the
pre-commit stratum gate blocks any commit that stages it.

- `run-cmd`, `extract-conflict-paths`, `rev-parse` and
  `push-resolution!` move unchanged to the new namespace
  `pr-lifecycle.conflict-resolution.git` (three layers).
- `resolve-pr-conflicts!` calls `git/extract-conflict-paths` and
  `git/push-resolution!`. `conflict-resolution` drops
  `babashka.process` and now uses two layers.
- The `conflict-resolution` ns docstring drops its slice history and
  names `conflict-resolution.git` (rule 600).
- Callers outside the namespace use only `classify-merge-state` and
  `resolve-pr-conflicts!`, which stay put. `conflict-resolution-test`
  reaches the plumbing, and redefines `push-resolution!`, through the
  new namespace.

### Commit 2: `-z` in both producers

- `enumerate-conflicts` runs `git ls-files --unmerged -z` and splits
  its output on NUL. Each entry keeps the `<mode> <sha> <stage>\t<path>`
  shape, so `parse-unmerged-line` is unchanged apart from its docstring.
- `extract-conflict-paths` runs
  `git diff --name-only --diff-filter=U -z` and splits on NUL.
- Docstrings for both say why `-z` is there.

### Commit 3: path names keep their whitespace (review fix)

- `run-cmd` returned stdout trimmed, which stripped leading whitespace
  from the first path and dropped a whitespace-only name. It now
  returns stdout as git wrote it; `rev-parse` trims its SHA itself.
  (`clojure.string/trim` stops at a non-whitespace character, and NUL
  is not whitespace, so trailing whitespace before a NUL survived.)
- Both producers drop only the empty strings between NULs, not blank
  ones, so a whitespace-only name stays in the list. A
  `git ls-files --unmerged` entry starts with its mode, so this changes
  nothing for `enumerate-conflicts` beyond consistency.

## Testing Plan

New regressions, each against a real conflicted merge:

- `dag-merge-exec-test/enumerate-conflicts-keeps-paths-verbatim-test`:
  conflicts on `src/say "hi".txt` and `src/back\slash.txt`. Every path
  is one of those names, exists in the worktree, and carries stages
  1, 2 and 3.
- `conflict-resolution-test/extract-conflict-paths-keeps-paths-verbatim-test`:
  a conflict on `say "hi".txt` lists exactly that path.
  `temp-conflict-repo!` now takes the conflicted path; the existing
  callers pass `conflict.txt`.
- `conflict-resolution-test/extract-conflict-paths-keeps-whitespace-test`:
  conflicts on `lead.txt` and on a file named by one space each list
  exactly that path. Trimming the output fails both; dropping blank
  entries fails the second.

The fixtures use ASCII names because the JVM encodes file names with
`sun.jnu.encoding`, which is ASCII under a POSIX locale: there a fixture
that writes `café.txt` creates `caf?.txt`, which git does not quote.

With both producers reverted to their main versions, the new tests fail
three assertions: each returns git's quoted form, and those paths do not
exist in the worktree.

Run on the JVM:

- After commit 1: `conflict-resolution-test`, `merge-test` and
  `normalize-resolution-shape-test` pass (35 tests, 100 assertions).
- After commit 3: `conflict-resolution-test`, `dag-merge-exec-test` and
  `merge-parent-branches-integration-test` pass (33 tests,
  113 assertions).

stratum-lint reports nothing for the changed files, and `--fix` leaves
them unchanged. clj-kondo reports no errors or warnings.

## Deployment Plan

No deployment. Internal namespaces only; no component interface changes.

## Related Issues/PRs

- Follows the merge-resolution namespace split (#2720).
- Follow-up: the merge-resolution curator scans only the files the merge
  left conflicted.

## Checklist

- [x] Both producers of `:merge/conflicts` paths pass `-z`
- [x] Regression tests fail on the old producers
- [x] Plumbing moved without body changes; stratum-lint clean
- [x] Each commit under 200 reportable lines; PR under 600
- [x] `bb pre-commit` passes for each commit
- [ ] CI green
- [ ] Copilot review addressed
