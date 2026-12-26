<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(phase-software-factory): a governed implement builds no context pack from a stale host worktree

## Overview

A governed run's implement phase builds its context pack (repository map, index, search results) from the host
worktree. Since #3394 its files in scope come from the capsule's checkout, but the pack still came from the host. In
governed mode that worktree is a placeholder cut on the host, and the agent's work happens in the capsule. When the
two are at different commits, the agent was shown a map, index and search results of files the capsule does not
hold. Implement now builds its context pack from the host worktree only when the host worktree is at the commit the
capsule's clean checkout is at, and uses it only when the bytes of the files it holds are the capsule's. Otherwise
it uses no pack. It records which one it used, and says so at warn level when it has no repository index.

## Motivation

Governed acquisition builds a host worktree first, then the capsule (`governed_environment/acquire!`). Implement's
`build-context-pack` indexes `:execution/worktree-path`, the host worktree. Since #3394, `resolve-existing-files`
reads a governed run's files in scope from the capsule's checkout and never takes the pack's `:existing-files`. The
pack's repository map, index and search results still reach the implementer as `:task/repo-map`, `:task/repo-index`
and `:task/context-pack`.

The two differ in a governed DAG chain A → B. B's base branch is `task/A`, which exists only on the remote. The host
cannot cut B's placeholder from it, and `create-empty-worktree` falls back to the host's HEAD. B's capsule clones
`task/A`. B's agent was shown a map and index of the files from before A's work, while its capsule held A's work. #3351
makes DAG tasks
governed in a governed run, which makes this case reachable. A standalone governed run on a host behind the remote
had the same mismatch.

Fetching `task/A` into the host to cut the placeholder from it is ruled out: a checkout runs the host's hooks and
the tree's `.gitattributes` filters on content the capsule made.

The same commit does not mean the same bytes. A host checkout's filters (Git LFS's smudge, end-of-line conversion)
or hooks can leave a file whose bytes differ from the capsule's while both report a clean worktree. So the pack is
checked against the capsule file by file before it is used.

## Changes in Detail

1. `implement_context.clj`:
   1. `capsule-git` (layer 0): a git command line run in a capsule's checkout (`capsule-checkout/capsule-target`,
      from #3394) through its execute-fn, giving its trimmed output, or nil when it exits non-zero or throws.
   2. `host-git` (layer 0): git with the given arguments in the host worktree, the same way. It runs with
      `release-executor/local-git-env`, as release's host git does: a git hook exports `GIT_DIR` and
      `GIT_WORK_TREE`, and a git that inherits them reads the hook's repository instead.
   3. Both catch every throwable with slingshot's `try+`, and give nil only for an ordinary failure. An Error, or an
      InterruptedException anywhere in the cause chain (an exec's own exception can wrap one), propagates through
      `resource-cleanup/fatal-cause` and `propagate!`, which sets the thread's interrupt flag again. This is the
      pattern the event-stream boundaries use. `deps.edn` gains `resource-cleanup`.
   4. `capsule-head` (layer 1): `git rev-parse HEAD` in the capsule, or nil when `git status --porcelain` shows any
      change or either command fails. A capsule with uncommitted changes holds more than its commit.
   5. `host-head` (layer 1): `git rev-parse HEAD` in the host worktree, or nil when git fails there.
   6. `pack-paths` (layer 0): the files whose contents a context pack holds, its files and its search results'
      files.
   7. `pack-matches-capsule?` (layer 1): runs `git hash-object --no-filters -- <paths>` once on the host and once in
      the capsule, and compares the output. `--no-filters` gives the ids of the bytes on disk on each side, whatever
      either side's checkout filters did. A pack with no files matches. A failure on either side, a missing file
      included, does not.
   8. `context-source` (layer 2): `:worktree` for a run `capsule-checkout/capsule-target` gives no capsule for (a
      local run, whose worktree is its workspace), without running git. In governed mode, `:worktree` when both heads
      are known and equal,
      else `:capsule`. A commit either side cannot read counts as not equal.
2. `implement.clj`:
   1. `build-implement-task` decides the source once, when there is no cached pack, and builds the host pack only
      when `context-source` gives `:worktree`. A run is governed when `capsule-checkout/capsule-target` gives a
      capsule, the test `resolve-existing-files` uses, so the record matches where the files came from. A governed
      run uses that pack only when `pack-matches-capsule?`. A governed run with no pack, because it was not allowed,
      could not be built or did not match, records `:capsule` and has no `:task/repo-map`, `:task/repo-index` or
      `:task/context-pack`. Its files in scope come from the capsule's checkout either way
      (`capsule-checkout/load-files-in-scope`, from #3394, unchanged). It returns the source as `:context-source`.
   2. `enter-implement` carries the source as `:execution/context-source`, so later attempts reuse it as they reuse
      the cached files and pack. On first use of `:capsule` it logs `:implement/context-from-capsule` at warn level,
      with its text from the catalog. The result's output carries `:code/context-source`, which travels with the
      implement artifact as `:code/base-refs` does.
3. `config/phase/messages/en-US.edn`: `:implement/context-from-capsule`, which says no context pack from the host
   worktree matches the capsule's workspace.

A governed run whose host worktree and capsule are at different commits has no repository index or search ranking
in implement. A context pack built inside the capsule is the follow-up that restores it.

## Testing Plan

1. JVM, `components/phase-software-factory`, new `implement_context_source_test`. The capsule is a fake
   `:execution/execute-fn`, the host worktree's git a stub of `host-git`, and the context pack a fake in the shape
   `context-pack/->pack-context` gives.
   1. A local run is `:worktree`, and no git runs.
   2. A host worktree at the capsule's commit, with a clean capsule: `:worktree`. The host pack is built, and its
      files are the ones shown.
   3. An A → B chain: the host worktree at the host's commit, the capsule at task A's. `:capsule`, no host pack is
      built, and the file shown is the capsule's, read with `cat`.
   4. Not equal: a host worktree git cannot read, as a placeholder with no base commit; a capsule whose rev-parse
      fails; a capsule with an uncommitted change; a capsule exec that throws.
   5. An interrupt, as the cause of an ex-info from the capsule exec or from the host's `shell/sh`, propagates with
      the thread's flag set. A `StackOverflowError` from either propagates. An ordinary exception from the host's
      git gives nil.
   6. `enter-implement`: the context carries `:execution/context-source :capsule`, the output carries
      `:code/context-source :capsule`, and the warning is logged once with catalog text. A later attempt with the
      source recorded logs nothing.
   7. A host worktree at the capsule's commit whose file hashes differently: the pack is built and not used,
      `:capsule`, the capsule's file shown, and the capsule ran `git hash-object --no-filters -- 'src/a.clj'`. The
      same for a hash-object that fails on the host, in the capsule, or on both.
   8. A pack that could not be built, with the heads equal: `:capsule`, and the capsule's file shown.
   9. `pack-paths` gives a pack's files and its search results' files, each once.
   10. `host-head` runs git with the env `release-executor/local-git-env` gives, stubbed to a marker.
2. JVM, `projects/miniforge`, new `implement_context_source_integration_test`, with a real host git repository
   in a temp directory, hooks off, deleted after. Each test spawns git several times, so it sits with the
   project's tests.
   1. `host-head` reads the repository's commit. It gives nil for a directory that is not a repository, and for a
      repository with no commit, where `git rev-parse HEAD` prints `HEAD` and exits 128.
   2. Through `build-implement-task` with the real `host-head` and context pack: the capsule at task A's commit
      gives the capsule's file and no host pack; the capsule at the host's commit, with the committed file's id,
      gives the host pack; the same after the host's file is changed in place gives the capsule's file.
3. Mutants, each run against both namespaces:
   1. Always use the host pack.
   2. Ignore a capsule's uncommitted changes.
   3. Do not record the source in the output.
   4. Ignore git's exit code on the host.
   5. The first version's catch (rethrow a bare InterruptedException, nil for anything else), in the capsule's git.
   6. The same, in the host's git.
   7. Use the host pack without the byte check.
   8. Keep `:worktree` when no pack was built.
   9. Host git inherits the environment.
   10. Two failed hash-objects count as a match.
   11. Search results' files not checked.
4. With `implement_test`, `implement_retry_test`, `review_repair_loop_test`, `implement_result_usage_test`,
   `implement_spend_test` and `implement_retry_integration_test`.
5. stratum-lint check, then `--fix` on a copy. clj-kondo.

### Results

1. The two new namespaces: 8 tests, 31 assertions, no failure. The component tests take under 52 ms each, warm;
   the propagation test takes 0.3 ms. The integration tests take 155 ms and 217 ms, which is why they are in
   `projects/miniforge`.
2. With `implement_test`, `implement_retry_test`, `review_repair_loop_test`, `implement_result_usage_test`,
   `implement_spend_test` and `implement_retry_integration_test`: 132 tests, 520 assertions, no failure.
3. Each mutant fails tests, out of the new tests:
   1. Always use the host pack: 16 failures.
   2. Ignore a capsule's uncommitted changes: 1 failure.
   3. Do not record the source in the output: 1 failure.
   4. Ignore git's exit code on the host: 1 failure, the repository with no commit, where `git rev-parse HEAD`
      prints `HEAD` and exits 128.
   5. The first version's catch in `capsule-head`: 2 failures, the wrapped interrupt and the `StackOverflowError`.
   6. The same in `host-head`: 2 failures, the same two.
4. stratum-lint check, then `--fix` on a copy: no finding in the source; the new test files take its stratum
   labels. clj-kondo: no error or warning. The pre-commit hook passed on each commit.

## Deployment Plan

No configuration change. A governed implement whose host worktree is not at its capsule's commit now reads its
files from the capsule and has no repository index. It logs `:implement/context-from-capsule` at warn level when
that happens. A local run is unchanged and runs no extra git.

## Related Issues/PRs

1. #3351 makes a governed run's DAG tasks governed. Its review found this mismatch in a governed A → B chain.
2. A context pack built inside the capsule, so a governed run keeps its repository index, is planned next.

## Checklist

- [x] A governed implement builds a host context pack only when the host worktree is at the capsule's commit
- [x] Otherwise its files come from the capsule
- [x] Which source it used is recorded, and a run with no index logs a warning from the catalog
- [x] Local mode is unchanged
- [ ] Every Copilot finding fixed or answered
