<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(release-executor): read the pushed branch's sha from its exact ref

**Branch:** `fix/ls-remote-release-readers`

## Overview

`git ls-remote <remote> refs/heads/<branch>` also prints a ref such as
`refs/heads/a/refs/heads/<branch>`, which sorts first (issue #3052). The
governed release path's push probe,
`release-executor.sandbox/remote-branch-sha!`, took the first sha of the
output. If a decoy branch pointed at the pushed commit, a push that had
crashed read as done.

The parent PR, #3294, added `ls-remote-sha` to the dag-executor interface. This PR makes
release-executor's two readers use it: `sandbox/remote-branch-sha!` and
`git/remote-branch-sha!`. The second already read the exact line through a
private copy of the same parser; that copy is deleted. All three readers
now share one parser. This is the second of the two tasks in
`work/ls-remote-exact-ref.spec.edn`, which this PR files under
`work/done/`.

## Motivation

The push probe decides whether a release still owes a push. Reading a
decoy's sha there can report a crashed push as done, so the PR is opened,
or the release reported complete, for a branch that was never pushed.

## Changes in Detail

1. `sandbox/remote-branch-sha!` reads the sha with `dag/ls-remote-sha`.
   With no exact line it returns `{:success? true :sha nil}`: the branch
   does not exist, as empty output already said.
2. `git/remote-branch-sha!` calls `dag/ls-remote-sha` in place of its
   private `ls-remote-sha`, which is deleted.
3. The private copy skipped an exact line whose sha was empty
   (`not-empty`); the shared parser did not. The shared parser now skips it
   too, so `git/remote-branch-sha!` behaves as before, and the interface
   docstring says so.
4. `work/ls-remote-exact-ref.spec.edn` is filed as
   `work/done/ls-remote-exact-ref.spec.edn`.

Miniforge wrote the source change in dogfood (task 2 of the spec's run).
That run's release gate refused it: while restructuring `sandbox_test.clj`
the implementer deleted five unrelated tests, which its own reviewer
flagged without blocking. The supervising session took the source change
from the run's checkpoint, kept main's `sandbox_test.clj` and added only
the new test, dropped an unrelated message-catalog change, shortened the
new docstring, and used the `dag` alias the component already uses for
this interface.

## Testing Plan

1. `remote-branch-sha-reads-the-exact-ref-test` in `sandbox_test`: with a
   decoy listed before the branch, the branch's own sha; with only a
   decoy, `:success? true` and `:sha nil`. Restoring the first-token
   parse fails both.
2. `ls-remote-sha-test` in dag-executor: an exact line with an empty sha
   gives nil, and a later exact line with a sha gives that sha.
3. `git_test`'s `remote-branch-sha-reads-the-exact-ref-test`, against a
   real bare remote, still passes: a decoy alone gives nil, and with the
   branch pushed its sha is returned.
4. On the JVM, `sandbox-test`, `git-test` and `workspace-test` pass (102 tests, 421
   assertions).

## Deployment Plan

None. Library change; it takes effect on the next run.

## Related Issues/PRs

1. Issue [#3052](https://github.com/miniforge-ai/miniforge/issues/3052).
2. [#3294](https://github.com/miniforge-ai/miniforge/pull/3294), which added
   the shared parser.

## Checklist

- [x] Both release-executor readers use `dag/ls-remote-sha`.
- [x] The private copy in `git.clj` is deleted; no reader keeps its own
      parse.
- [x] Restoring the first-token parse fails the new sandbox test.
- [x] The shared parser skips an empty sha, as the deleted private copy did.
- [x] No test deleted; main's `sandbox_test.clj` is kept.
- [x] `sandbox-test` and `git-test` pass.
