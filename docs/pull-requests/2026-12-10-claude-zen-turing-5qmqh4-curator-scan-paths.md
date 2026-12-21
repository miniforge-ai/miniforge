<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(merge-resolution): the curator scans only the merge's conflicted files

## Overview

The merge-resolution curator (`curate :merge-resolution`, spec §6.1.2)
scanned the whole merge worktree for lines that start with `<<<<<<<`,
`=======` or `>>>>>>>`. A tracked file can hold such a line without any
conflict: line 3 of
`components/web-dashboard/resources/public/js/htmx-ws.js` is a 28-character
`====` comment underline. So every merge worktree of this repo reports
that file as conflicted, and the DAG multi-parent resolution loop always
fails:

1. Iteration 1 returns `:curator/markers-not-resolved`.
2. Later iterations return `:curator/recurring-conflict`.
3. `resolve-conflict!` returns `:anomalies/dag-multi-parent-unresolvable`.

This happens whatever the agent does. A Linux dogfood run hit it: a
4-parent fan-in task conflicted on
`components/trust-boundary/resources/config/trust-boundary/messages/system.edn`
and failed with `:resolution/reason :curator/recurring-conflict` after
3 iterations.

The curator now takes `:scan-paths`, the paths the merge left
conflicted, and checks only those. `resolve-conflict!` passes the paths
from the conflict input's `:merge/conflicts`.

## Layer

Domain (agent and workflow component internals). Base branch: `main`.

## Depends on

This PR depends on #2723, now merged (`-z` in `enumerate-conflicts`
and `extract-conflict-paths`). Without it a path git C-quotes would
name no file, the scoped scan would find no markers in it, and the
resolver would commit them.

## Changes in Detail

### Commit 1: stratum layout for `merge-resolution-test` (no behavior change)

Staging `merge_resolution_test.clj` runs the pre-commit
`stratum-lint --fix`, which adds Layer headings and `^{:stratum N}`
metadata and regroups the file. That output is its own commit, so the
logic commits stay readable. One "Tests: terminal anomalies" heading is
added by hand where the regroup left
`verify-failure-counts-as-no-progress-test` under "Tests: success path".
Every top-level form reads back equal to its old self.

### Commit 2: the curator takes `:scan-paths`

- `curate :merge-resolution` destructures `:scan-paths` and passes it
  to `scan-conflicted-paths`, which passes it to both scanners.
- `conflicted-paths-via-git-grep` appends `--` and the paths to its
  `git grep` when there are any. Two flags are new:
  - `--literal-pathspecs`: as a pathspec glob, `src/[id].clj` also
    matches `src/i.clj`.
  - `-z`: git grep C-quotes the names it reports, like `ls-files`, so
    without `-z` a quoted name would differ from its `:merge/conflicts`
    path. Only the empty strings between NULs are dropped, so a
    whitespace-only name is still reported.
- `conflicted-paths-via-file-walk`, the fallback for a non-git
  worktree, streams each of the paths instead of globbing the tree.
- With no paths, both scanners cover the whole tree, as before.
- The contract comment above the curator's errors says markers are
  checked in the merge's conflicted files, and why.

### Commit 3: the resolver passes the merge's conflicted paths

- `run-curator-check` takes the conflict input and passes
  `(mapv :path (:merge/conflicts conflict-input))` as `:scan-paths`.
- Spec §6.1.2 says `:curator/markers-not-resolved` checks the files the
  merge left conflicted, and why other files are not scanned.

## Behavior changes

- Markers outside the merge's conflicted files no longer count as
  unresolved. If the agent writes a conflict block into another file,
  the curator does not report it, and neither does the default verify
  step (`always-pass-verify-fn`).
- In a non-git worktree, the fallback now reads conflicted dotfiles,
  which its `{:hidden false}` glob skipped.
- If the path list is too long for one `git grep` command line,
  `shell/sh` throws, the scanner returns nil, and the file walk checks
  the same paths.

## Testing Plan

New regressions:

- `curator-merge-resolution-scope-test`:
  - A non-git worktree with a `====` banner in `docs/banner.js` and a
    resolved `src/conflict.clj`, scanned with
    `:scan-paths ["src/conflict.clj"]`, succeeds.
  - A git worktree with the banner, `src/[id].clj` and `src/i.clj` (both
    with markers), scanned with `:scan-paths ["src/[id].clj"]`, reports
    `:curator/markers-not-resolved` with exactly `["src/[id].clj"]`.
  - A git worktree with markers in `src/say "hi".clj` reports that path
    verbatim.
  - A git worktree with markers in a file named by one space reports
    that path.
- `merge-resolution-test/marker-like-line-outside-conflicts-test`: the
  conflict worktree gains a tracked banner file, `web/ws.js`, and
  `resolve-conflict!` with the resolving mock agent returns `dag/ok`
  after 1 iteration.

`budget-exhausted-test` and `progress-then-stuck-test` plant markers in
files the merge did not conflict on (`src/churn-N.txt`, `src/new.txt`).
Their conflict inputs now list those files, through a
`with-extra-conflicts` helper.

With the curator and resolver sources reverted to main, the first four
new tests fail six assertions; `marker-like-line-outside-conflicts-test`
reproduces the `:curator/recurring-conflict` failure. Dropping only
`--literal-pathspecs` fails the `src/[id].clj` test, and dropping only
`-z` fails the verbatim-path test, and dropping blank entries instead of
empty ones fails the one-space test.

Run on the JVM: `curator-merge-resolution-scope-test`,
`curator-merge-resolution-test`, `curator-test`,
`merge-resolution-test`, `merge-resolution-agent-test`,
`dag-monitor-test`, `merge-parent-branches-integration-test` and
`dag-merge-exec-test` pass (65 tests, 214 assertions).

stratum-lint reports nothing for the changed files, and `--fix` leaves
them unchanged. clj-kondo reports no errors. Its one warning, the unused
`host-repo` binding in `resolve-conflict!`, is on main too.

## Deployment Plan

No deployment. The `:scan-paths` input is optional; a caller that omits
it gets the whole-tree scan.

## Related Issues/PRs

- #2720 split `merge_resolution.clj` so this change can be committed.
- #2723 makes the scanned paths name real files.

## Checklist

- [x] The curator scans only `:scan-paths` when given; whole tree otherwise
- [x] `resolve-conflict!` passes the merge's conflicted paths
- [x] Spec §6.1.2 updated
- [x] Regressions fail on the old sources
- [x] Each commit under 200 reportable lines; PR under 600
- [x] `bb pre-commit` passes for each commit
- [ ] CI green
- [ ] Copilot review addressed
