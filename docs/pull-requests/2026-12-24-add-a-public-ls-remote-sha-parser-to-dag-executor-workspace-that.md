<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(dag-executor): read a branch's sha from ls-remote's exact ref line

**PR:** [#3294](https://github.com/miniforge-ai/miniforge/pull/3294)
**Branch:** `mf/add-a-public-ls-remote-sha-parser-to-dag-13f550d5`

## Overview

`git ls-remote <remote> refs/heads/<branch>` matches its pattern against
the tail of each ref, so it also prints a ref such as
`refs/heads/a/refs/heads/<branch>`, which sorts before
`refs/heads/<branch>`. `workspace/git-persist!` took the first sha of the
output (issue #3052). A decoy branch therefore made its
`--force-with-lease=<branch>:<sha>` push reject, and a decoy at HEAD's
commit made a clean worktree report `:no-changes? true` while the real
branch was never pushed.

This PR adds `ls-remote-sha` to dag-executor's workspace namespace and
interface. It returns the sha of the line whose ref is exactly
`refs/heads/<branch>`, or nil when there is none. `git-persist!` uses it.
This is the first of the two tasks in `work/ls-remote-exact-ref.spec.edn`.
The second task switches release-executor's two readers to the same
function and follows in its own PR.

## Motivation

A persist that is rejected, or skipped while reported as done, loses a
task's work without an error. The parser lives in dag-executor because
release-executor depends on it, so one function can serve all three
readers.

## Changes in Detail

1. `workspace/ls-remote-sha` splits the output into lines and returns the
   sha of the first line whose ref column, after the tab, equals
   `refs/heads/<branch>`. The match per line is a named helper,
   `exact-ref-sha`. Empty or nil output gives nil, so a branch that does
   not exist reads as before.
2. `interface/ls-remote-sha` exposes it and holds its contract.
3. `git-persist!` reads `remote-sha` with it. Its stratum moves from 1 to
   2, and the stratum autofix moved `git-restore!` above it to keep the
   layers in order; `git-restore!` is otherwise unchanged.

As generated, the change also moved four of `workspace.clj`'s error
strings into the `en-US` message catalog. That was outside the issue,
left other strings in the same functions raw, and its own review noted
that developer-facing strings belong in `system.edn` (rule 050). The
supervising session reverted it, so those strings are as on main. The
supervising session also named the per-line match, made nil output read
as empty, shortened the implementation's docstring to point at the
interface's, replaced a literal tab and newline in an OCI test stub with
escapes, added the clean-worktree tests below, and removed the work spec
from this PR. The spec is filed with the second task's PR.

## Testing Plan

1. `ls-remote-sha-test`: an exact line returns its sha; a decoy before the
   exact line returns the exact line's sha; a decoy alone, empty output,
   nil output and output with other branches only return nil.
2. `git-persist!-decoy-ls-remote-rejected-test`:
   1. A dirty worktree with a decoy before the exact line pushes with
      `--force-with-lease` on the exact line's sha.
   2. A dirty worktree with only a decoy pushes with an empty lease (the
      branch must not exist), never the decoy's sha.
   3. A clean worktree whose HEAD only a decoy names, with the exact
      branch absent or at another sha, pushes plainly and does not report
      `:no-changes?`.
3. The OCI executor's persist test stubs `ls-remote` with a real
   `<sha>\t<ref>` line.
4. On the JVM, `workspace-test` and `oci-cli-test` (101 tests, 359
   assertions) pass. Restoring the old first-token parse fails 8
   assertions, including both clean-worktree cases.

## Deployment Plan

None. Library change; it takes effect on the next run.

## Related Issues/PRs

1. Issue [#3052](https://github.com/miniforge-ai/miniforge/issues/3052).
2. The second task (release-executor's readers) follows in its own PR.

## Checklist

- [x] `ls-remote-sha` returns only the exact ref's sha, nil otherwise.
- [x] `git-persist!` reads the remote sha with it, for dirty and clean
      worktrees.
- [x] Restoring the old first-token parse fails the new tests.
- [x] The out-of-scope catalog change is reverted.
- [x] `workspace-test` and `oci-cli-test` pass.
