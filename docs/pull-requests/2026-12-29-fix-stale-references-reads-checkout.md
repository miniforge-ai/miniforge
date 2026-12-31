<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): the stale-references gate reads the task's checkout

## Overview

The `:stale-references` gate now reads the task's checkout: the capsule's in a governed run, the worktree otherwise.
Every read it makes (the change base, the changed paths, each path's content at the base and now, and the search for
files that still use a removed name) runs where the other gates' reads run.

## Motivation

1. In a governed run the task's work is in the capsule's checkout. A gate that checks the work has to read it there,
   as `:lint`, `:format` and `:no-secrets` already do.

## Behaviour change

1. A governed task that passed this gate can now be denied, because the gate now reads its work.
2. A denial names each removed def and the files outside the change that still use it, with the first line in each
   (`:stale-references/stale` and `:stale-references/hit`). Paths are relative to the checkout.
3. A checkout below its repository's top is refused with `:git-change/below-top`, which names the checkout (the
   capsule's workdir in a governed run).
4. A read that does not finish denies with `:stale-references/git-unfinished`, which names how it ended. No read
   runs after it, so a capsule that stops answering costs one read's deadline, not one per remaining path.
5. A changed path that is absolute or has a `..` segment is no longer read for its content now; before, it was read
   under the worktree.
6. A changed file named `-` at the checkout's top is read as that file. The shared read script
   (`git-change/regular-file-cat`) reads a relative path as `./<path>`, so `cat` never takes it for its standard
   input; absolute paths are unchanged.

## Changes in Detail

1. `stale-references.repo`: each reader takes the gate's context and no worktree argument. `git` runs
   `git-change/git-argv`'s argv through `git-change/answer-argv` and `git-change/run`, so it goes to the capsule's
   checkout through `:execution/execute-fn`, or to `:execution/worktree-path` on the host, under
   `:gate/git-timeout-ms`. `after-content` reads through `git-change/file-text`, and only a
   `git-change/relative-path?` path. `change-base` resolves the base in the same checkout.
2. `stale-references.check/check-stale-references`: the gate's own probe of the worktree's prefix is gone.
   `git-change/failing-closed` already probes the checkout every read now goes to, and refuses one below its
   repository's top. The check is skipped with a warning only when the context names no checkout
   (`git-change/checkout?`).
3. `:stale-references/no-worktree` now says that no checkout is named: no capsule and no worktree path.
4. The changed-path listing keeps its own `git diff --name-only` with deletions, not `git-change/changed-paths`,
   which leaves deleted files out: a deleted producer has lost every name.
5. `git-change/regular-file-cat` prefixes a relative path with `./` before it tests or reads it. Both its callers,
   this gate's `after-content` and the syntax gate's `checkout-sources`, pass paths relative to the checkout; the
   syntax gate reads only files with a form extension, so it never reads `-`.

## Cost

1. One gate run makes about 3 + C + 3N + 3F + Σ(1 + R) reads: one prefix probe, up to two per base candidate (C),
   two listings, three per changed path (N), up to three consumer searches per producer family (F, at most N), and
   per removed name one search plus one first-line read per in-scope file (R) until 8 are found.
2. `refs/max-tokens` caps the removed names at 24 and `refs/max-files-per-token` the hits at 8 per name. Each read
   is bounded by `:gate/git-timeout-ms` (60 s).

## Limits

1. No cap bounds N, the changed paths, or R, the in-scope files read for a name before 8 hits are found.
2. In a governed run each read is a capsule exec, which costs more than a host process.
3. The reads are bounded per call, not by the run's deadline, as every gate's reads are.

## Testing

1. Project rows in `stale-references-governed-integration-test`, the gate as registered on `git-fixtures/capsule-ctx`
   over a real repository, with no host worktree:
   1. An attempt that deleted a producer whose def a consumer calls, with an empty artifact, is denied (370 ms).
   2. A def renamed on disk, the artifact naming only the path, is denied (371 ms).
   3. A capsule checkout below its repository's top is refused, naming the capsule's workdir (140 ms).
   4. A consumer search the capsule stops at its deadline denies as unfinished, and no command runs after it (260 ms).
   5. A retry whose attempt committed a def's removal, with an empty artifact and the task base, is denied (463 ms).
   6. A first base read the capsule stops at its deadline, the artifact naming only paths, denies as unfinished, and
      no current file is read after it (194 ms).
   7. A producer named `-` that keeps its def on disk passes (249 ms).
2. `git-change-run-test`: the gate's git runs in the capsule under the configured deadline and not on the host; on a
   local run it runs in the worktree.
3. `git-unfinished-gates-test`: on a local run, a worktree below its repository's top is refused by the checkout's
   probe; an executor's error or exit 1 denies stale-references as it does lint and format.
4. The gate's other rows now pass the worktree in the context. In `checkout-below-top-integration-test`, the row whose
   capsule checkout is the repository's top and whose host worktree is `src/` now expects the gate to read the capsule
   and pass; the refusal of a capsule checkout below its top is the governed row in item 1.3.
5. `git-change-test`: on the host and in a capsule, a file named `-` is read, not standard input.
6. The stale-references, git-change, unfinished, failed-read, answer-exit and decide namespaces with the project rows:
   130 tests, 751 assertions, 0 failures.
7. Eight mutants, each killed: reads to the host again, the content read to the host, the listing without
   deletions, the gate's git built apart from `git-change`'s, git reads that go on after one gave no answer, current
   file reads that go on after one, a relative path read as given, and a base that is always `HEAD`.

## Size

326 reportable lines in five commits, under the 600-line budget.

## Checklist

- [x] Every read of the gate is of the task's checkout
- [x] A governed denial names the removed def and its consumers
- [x] Each behaviour change has a test, and a mutant each test kills
