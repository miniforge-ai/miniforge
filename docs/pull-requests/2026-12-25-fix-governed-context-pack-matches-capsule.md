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
it uses no pack. It records which one it used, and says so at warn level when it has none.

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
   worktree matches the capsule's workspace, so implement has no repository map, index or search results.

A governed run whose host worktree and capsule are at different commits has no repository index or search ranking
in implement. A context pack built inside the capsule is the follow-up that restores it.

## Testing Plan

1. JVM, `components/phase-software-factory`, new `implement_context_source_test`. The capsule is a fake
   `:execution/execute-fn` that answers as `dag-executor/execute!` does, the capsule reader's `sh -c` script
   included. The host worktree's git is a stub of `host-git`, and the context pack a fake in the shape
   `context-pack/->pack-context` gives. A governed context sets `:execution/mode :governed`.
   1. A local run is `:worktree`, and no git runs.
   2. `pack-paths` gives a pack's files and its search results' files, each once, files first.
   3. `enter-implement`: the context carries `:execution/context-source :capsule`, the output carries
      `:code/context-source :capsule`, and the warning is logged once with catalog text. A later attempt with the
      source recorded logs nothing.
   4. `host-head` runs git with the env `release-executor/local-git-env` gives, stubbed to a marker.
   5. An A → B chain: the host worktree at the host's commit, the capsule at task A's. `:capsule`, no host pack is
      built, the task has no `:task/repo-map`, `:task/repo-index` or `:task/context-pack`, and the file shown is
      the capsule's, read by the capsule reader.
   6. A host worktree at the clean capsule's commit: `:worktree`, the pack is built, and the task has all three.
   7. Not equal: a host worktree git cannot read, as a placeholder with no base commit; a capsule whose rev-parse
      fails; a capsule with an uncommitted change; a capsule exec that throws.
   8. A host worktree at the capsule's commit whose file hashes differently: the pack is built and not used,
      `:capsule`, none of the three, and the capsule ran `git hash-object --no-filters -- 'src/a.clj'`. A
      hash-object that fails on the host, in the capsule, or on both is no match. A pack that could not be built:
      `:capsule`, none of the three.
   9. A run with an execute-fn but no governed mode, whose files `capsule-checkout/capsule-target` reads from the
      host: `:worktree`, its pack used, and no git in the capsule.
   10. An interrupt, as the cause of an ex-info from the capsule exec or from the host's `shell/sh`, propagates with
       the thread's flag set. A `StackOverflowError` from either propagates. An ordinary exception from the host's
       git gives nil.
2. JVM, `projects/miniforge`, new `implement_context_source_integration_test`, with a real host git repository and a
   capsule checkout in temp directories, hooks off, deleted after. The capsule fake runs commands other than its
   git answers with `sh -c` in that checkout. Each test spawns git and sh several times, so it sits with the
   project's tests.
   1. `host-head` reads the repository's commit. It gives nil for a directory that is not a repository, and for a
      repository with no commit, where `git rev-parse HEAD` prints `HEAD` and exits 128.
   2. Through `build-implement-task` with the real `host-head` and context pack: the capsule at task A's commit
      gives no host pack and the capsule checkout's file; the capsule at the host's commit, with the committed
      file's id, gives the host pack's map, index and context; the same after the host's file is changed in place
      gives a pack that is built and not used.
3. Mutants, each run against both namespaces:
   1. Use the host pack without the byte check.
   2. Keep `:worktree` when no pack was built.
   3. Host git inherits the environment.
   4. Two failed hash-objects count as a match.
   5. Search results' files not checked.
   6. A catch that gives nil for anything, an interrupt or an Error too, in the capsule's git.
   7. The same, in the host's git.
   8. Ignore a capsule's uncommitted changes.
   9. Always use the host pack.
   10. Do not record the source in the output.
   11. Ignore git's exit code on the host.
   12. `governed?` read from `:execution/execute-fn` alone, not from `capsule-checkout/capsule-target`.
   13. `context-source` builds its capsule from `:execution/execute-fn` alone, without the governed mode.
4. With `implement_test`, `implement_retry_test`, `review_repair_loop_test`, `implement_result_usage_test`,
   `implement_spend_test`, `implement_retry_integration_test`, `capsule_checkout_test` and
   `capsule_checkout_shell_integration_test`.
5. `poly check` on the tree merged with main.
6. stratum-lint check, then `--fix` on a copy. clj-kondo.

### Results

On the tree merged with main c97a43fa30:

1. The two new namespaces: 12 tests, 53 assertions, no failure. The component tests take 0.0–45.6 ms each,
   the fastest of three runs in one JVM. The integration tests take 200 ms and 433 ms, which is why they are in `projects/miniforge`.
2. With the eight other namespaces: 133 tests, 544 assertions, no failure.
3. Each mutant fails tests, out of the new tests:
   1. Use the host pack without the byte check: 5 failures.
   2. Keep `:worktree` when no pack was built: 3 failures.
   3. Host git inherits the environment: 1 failure.
   4. Two failed hash-objects count as a match: 1 failure.
   5. Search results' files not checked: 1 failure.
   6. A catch that gives nil for anything, in the capsule's git: 2 failures.
   7. The same, in the host's git: 2 failures.
   8. Ignore a capsule's uncommitted changes: 1 failure.
   9. Always use the host pack: 10 failures.
   10. Do not record the source in the output: 1 failure.
   11. Ignore git's exit code on the host: 1 failure.
   12. `governed?` from `:execution/execute-fn` alone: 2 failures.
   13. `context-source` from `:execution/execute-fn` alone: 1 failure.
4. `poly check`: no error.
5. stratum-lint check, then `--fix` on a copy: no finding; the test files keep the layout the fix gives them.
   clj-kondo: no error or warning. The pre-commit hook passed on each commit.

## Deployment Plan

No configuration change. A governed implement whose host worktree is not at its capsule's commit, or whose pack's
files differ from the capsule's, now has no repository map, index or search results. It logs
`:implement/context-from-capsule` at warn level when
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
