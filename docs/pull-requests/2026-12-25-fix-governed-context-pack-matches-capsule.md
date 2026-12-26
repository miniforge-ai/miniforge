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
hold. Implement now builds its context pack from the host worktree only when the host worktree and the capsule's
checkout are clean at the same commit, and uses it only when the bytes of the files it holds are the capsule's.
Otherwise it uses no pack. A governed run decides this and builds the pack afresh on every entry, a review repair's
included, and reads its files in scope from the capsule's checkout on every entry, never from an earlier pass's
cache. It records which source it used, and says so at warn level when it has none. Its git probes, in the capsule
and in the host worktree, run within deadlines set in `config/phase/implement-probes.edn`.

## Motivation

Governed acquisition builds a host worktree first, then the capsule (`governed_environment/acquire!`). Implement's
`build-context-pack` indexes `:execution/worktree-path`, the host worktree. Since #3394, `resolve-existing-files`
reads a governed run's files in scope from the capsule's checkout and never takes the pack's `:existing-files`. The
pack's repository map, index and search results still reach the implementer as `:task/repo-map`, `:task/repo-index`
and `:task/context-pack`.

The two differ in a governed DAG chain A → B. B's base branch is `task/A`, which exists only on the remote. The
host cannot cut B's placeholder from it, and `create-empty-worktree` falls back to the host's HEAD. B's capsule
clones `task/A`. B's agent was shown a map and index of the files from before A's work, while its capsule held A's
work. #3351 makes DAG tasks governed in a governed run, which makes this case reachable. A standalone governed run
on a host behind the remote had the same mismatch.

Fetching `task/A` into the host to cut the placeholder from it is ruled out: a checkout runs the host's hooks and
the tree's `.gitattributes` filters on content the capsule made.

The same commit does not mean the same bytes. A host checkout's filters (Git LFS's smudge, end-of-line conversion)
or hooks can leave a file whose bytes differ from the capsule's while both report a clean worktree. So the pack is
checked against the capsule file by file before it is used.

## Changes in Detail

1. `implement_context.clj`:
   1. `capsule-git` (layer 0): a git command line run in a capsule's checkout (`capsule-checkout/capsule-target`,
      from #3394) through its execute-fn, giving its trimmed output, or nil when it exits non-zero or throws. It
      passes `:timeout-ms`, `:implement/capsule-git-timeout-ms`; the executor stops a command at the deadline and
      gives a non-zero exit, so a stalled git means no pack rather than a wait for the executor's own bound. An
      exec that returns with the thread's interrupt flag set, as the command transport does for a cancelled run,
      throws InterruptedException, as gate's capsule file reads do.
   2. `host-git` (layer 0): git with the given arguments in the host worktree, through
      `release-executor/run-bounded` within `:implement/host-git-timeout-ms`. A git past the deadline, a checkout
      filter that stalls for one, counts as a failure, so no pack. A run `run-bounded` ended at an interrupt throws
      InterruptedException. It runs with `release-executor/local-git-env`, as release's host git does: a git hook
      exports `GIT_DIR` and `GIT_WORK_TREE`, and a git that inherits them reads the hook's repository instead. It
      passes `-c core.fsmonitor=false`, as the worktree executor's `hook-free-git-args` does: the worktree shares the
      host checkout's config, and `status` would start the fsmonitor program it names.
   3. Both catch every throwable with slingshot's `try+`, and give nil only for an ordinary failure. An Error, or an
      InterruptedException anywhere in the cause chain (an exec's own exception can wrap one), propagates through
      `resource-cleanup/fatal-cause` and `propagate!`, which sets the thread's interrupt flag again. This is the
      pattern the event-stream boundaries use. `deps.edn` gains `resource-cleanup`, and `slingshot`, which the
      component used without declaring it.
   4. `clean-commit` (layer 0): the commit a `git status --porcelain=v2 --branch` output names on its
      `# branch.oid` line, or nil when it lists any entry, names no commit (`(initial)`, or no such line), or git
      failed. One command gives both the commit and whether the checkout is clean, so a commit between two probes
      cannot pair one commit with another's status.
   5. `capsule-head` (layer 1): `clean-commit` of `git status --porcelain=v2 --branch` in the capsule. An
      untracked file is an entry: a capsule with uncommitted changes holds more than its commit.
   6. `host-head` (layer 1): the same in the host worktree, with `--untracked-files=no`. The pack's map and index
      count lines in tracked files the pack does not hold, so a changed tracked file counts whether or not the pack
      holds it. The index lists HEAD's tree (`repo-index/build-index`), so an untracked file never reaches the pack
      and does not count.
   7. `pack-paths` (layer 0): the files whose contents a context pack holds, its files and its search results'
      files.
   8. `pack-matches-capsule?` (layer 1): runs `git hash-object --no-filters -- <paths>` once on the host and once in
      the capsule, and compares the output. `--no-filters` gives the ids of the bytes on disk on each side, whatever
      either side's checkout filters did. A pack with no files matches. A failure on either side, a missing file
      included, does not.
   9. `context-source` (layer 2): `:worktree` for a run `capsule-checkout/capsule-target` gives no capsule for (a
      local run, whose worktree is its workspace), without running git. In governed mode, `:worktree` when both heads
      are known and equal, else `:capsule`. A commit either side cannot read counts as not equal. Both heads are nil
      for a worktree with changes, so `:worktree` means both are clean at the same commit. Their tracked files then
      hold that commit's blobs, and can differ only by what checkout filters did, which `pack-matches-capsule?`
      checks for the pack's files.
   10. `resolve-existing-files` (layer 0): a governed run reads its files in scope from the capsule's checkout on
       every entry. `:execution/cached-files`, the first pass's read, is for a local run only: a review repair
       re-enters implement after an earlier pass committed in the capsule, and the cache still held the files from
       before. A local run keeps the cache; that its cache goes stale too is a separate follow-up.
2. `implement.clj`:
   1. `build-implement-task` decides the source on every entry, and builds the host pack only when
      `context-source` gives `:worktree`. A governed run never reuses a cached pack: an earlier pass, a review
      repair's, can have committed in the capsule since, and both sides can have moved to a new commit together,
      which a check of the checkouts alone would not show. A probe that failed on one pass does not keep the pack
      away on the next. A local run reuses its pack as before, and its source is `:worktree` with no git. A run is
      governed when `capsule-checkout/capsule-target` gives a
      capsule, the test `resolve-existing-files` uses, so the record matches where the files came from. A governed
      run uses that pack only when `pack-matches-capsule?`. A governed run with no pack, because it was not allowed,
      could not be built or did not match, records `:capsule` and has no `:task/repo-map`, `:task/repo-index` or
      `:task/context-pack`. Its files in scope come from the capsule's checkout either way
      (`capsule-checkout/load-files-in-scope`, from #3394, unchanged). It returns the source as `:context-source`.
   2. `enter-implement` records the source as `:execution/context-source`, which only keeps the warning from
      repeating. When the source becomes `:capsule`, on the first attempt or a later one, it logs
      `:implement/context-from-capsule` at warn level, with its text from the catalog, and records the new source.
      A governed run's pack is never carried in the context. The result's output and its `:artifact` carry
      `:code/context-source`. `response/success` sets `:artifact` to the output, so a curated result has both, and
      on completion the phase keeps `lightweight-curated-artifact` of the `:artifact`.
3. `config/phase/messages/en-US.edn`: `:implement/context-from-capsule`, which says no context pack from the host
   worktree matches the capsule's workspace, so implement has no repository map, index or search results.
4. `implement_probes_config.clj` (new) and `config/phase/implement-probes.edn` (new):
   `:implement/capsule-git-timeout-ms` and `:implement/host-git-timeout-ms`, 60000 each, checked when the namespace
   loads against a schema that requires both and requires a whole number of at least 1 for each, as gate's
   `timeouts_config` checks its read deadline. `deps.edn` gains `config`.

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
      `:code/context-source :capsule`, and the warning is logged once with catalog text. `:leave` completes the
      phase, and its `:artifact` carries `:code/context-source :capsule`. A later attempt with the source recorded
      logs nothing. A later pass that recorded `:worktree` and cached the pack, with the capsule now at another
      commit, logs a second warning, records `:capsule` and has no cached pack.
   4. `host-head` runs git through a stub of `run-bounded`: with the env `release-executor/local-git-env` gives,
      stubbed to a marker, `-c core.fsmonitor=false` before `status`, and `:implement/host-git-timeout-ms`.
      `clean-commit` gives a clean status's commit, and nil for a listed entry, `(initial)`, no `# branch.oid` line,
      empty output and nil.
   5. An A → B chain: the host worktree at the host's commit, the capsule at task A's. `:capsule`, no host pack is
      built, the task has no `:task/repo-map`, `:task/repo-index` or `:task/context-pack`, and the file shown is
      the capsule's, read by the capsule reader.
   6. A host worktree at the clean capsule's commit: `:worktree`, the pack is built, and the task has all three.
   7. Not equal: a host worktree git cannot read, as a placeholder with no base commit; a capsule whose status
      fails; a capsule with a changed file or an untracked one; a capsule exec that throws; a host worktree whose
      status shows a changed tracked file.
   8. A capsule probe that the executor stopped at its deadline (exit 124, `:timed-out?`) gives `:capsule`, and
      every probe passed `:timeout-ms` equal to the configured deadline. A host git `run-bounded` stopped at its
      deadline gives no commit, and so does one that exits non-zero, whatever it printed.
   9. A cached pack in a governed run: built again while the capsule is clean at the host's commit with the same
      bytes; no pack, `:capsule`, after the capsule moved to another commit; no pack when the capsule is clean at
      the host's commit but a file's bytes changed. A recorded `:capsule` with both sides now clean at one commit
      gives `:worktree` and a built pack.
   10. A host worktree at the capsule's commit whose file hashes differently: the pack is built and not used,
      `:capsule`, none of the three, and the capsule ran `git hash-object --no-filters -- 'src/a.clj'`. A
      hash-object that fails on the host, in the capsule, or on both is no match. A pack that could not be built:
      `:capsule`, none of the three.
   11. A run with an execute-fn but no governed mode, whose files `capsule-checkout/capsule-target` reads from the
      host: `:worktree`, its pack used, and no git in the capsule.
   12. An interrupt, as the cause of an ex-info from the capsule exec or from the host's `run-bounded`, propagates
       with the thread's flag set, and so do a capsule exec that returns a result with the flag set and a host git
       `run-bounded` ended at an interrupt. A `StackOverflowError` from either propagates. An ordinary exception
       from the host's git gives nil.
   13. A governed entry with files an earlier pass cached reads src/a.clj from the capsule, not the cache. A local
       run with cached files still takes them.
2. JVM, `components/phase-software-factory`, new `implement_probes_config_test`: the shipped
   `implement-probes.edn` is the value loaded, both deadlines positive whole numbers. Deadlines of 1 are taken. For
   each key, the other set: missing, 0, -1, 1.5, a string and nil are refused.
3. JVM, `projects/miniforge`, new `implement_context_source_integration_test`, with a real host git repository and a
   capsule checkout in temp directories, hooks off, deleted after. Both hold the same src/a.clj and src/b.clj. The
   capsule fake answers a clean `git status --porcelain=v2 --branch` at a given commit, and runs every other command,
   `git hash-object` and the capsule reader's script included, with `sh -c` in that checkout. Each test spawns git
   and sh several times, so it sits with the project's tests.
   1. `host-head` reads the repository's commit, still with an untracked file added. It gives nil after a tracked
      file is changed, for a directory that is not a repository, and for a repository with no commit, whose status
      names the commit `(initial)`.
   2. Through `build-implement-task` with the real `host-head`, context pack and capsule hash: the capsule at the
      host's commit with the same bytes gives the host pack's map, index and context; after the capsule's src/a.clj
      changes while its status still reads clean, the pack is built and not used; the capsule at task A's commit
      gives no host pack and the capsule checkout's file; and with the capsule's file restored and the host's
      src/b.clj changed, which the pack does not hold, no pack is built.
4. Mutants, each run against the three namespaces:
   1. Use the host pack without the byte check.
   2. Keep `:worktree` when no pack was built.
   3. Host git inherits the environment.
   4. Two failed hash-objects count as a match.
   5. Search results' files not checked.
   6. A catch that gives nil for anything, an interrupt or an Error too, in the capsule's git.
   7. The same, in the host's git.
   8. Ignore an entry a status lists, on either side.
   9. Always use the host pack.
   10. Do not record the source in the output.
   11. Ignore git's exit code on the host.
   12. `governed?` read from `:execution/execute-fn` alone, not from `capsule-checkout/capsule-target`.
   13. `context-source` builds its capsule from `:execution/execute-fn` alone, without the governed mode.
   14. Reuse a cached governed pack instead of building it afresh.
   15. Take a recorded source instead of deciding again.
   16. No warning when the source changes to `:capsule`.
   17. The changed source not recorded.
   18. A governed pack kept in the context.
   19. An interrupt returned with the flag set read as a failed git.
   20. No deadline on a capsule probe.
   21. Count an untracked host file as a change.
   22. A capsule deadline of 0 or less taken.
   23. A host deadline of 0 or less taken.
   24. A governed entry takes the cached files when there are any.
   25. A host git ended at an interrupt read as a failed git.
   26. No deadline on a host probe.
   27. fsmonitor left on for host git.
   28. `(initial)` read as a commit.
   29. No `# branch.oid` line read as an empty commit.
   30. The source not written to the result's `:artifact`.
5. With `implement_test`, `implement_retry_test`, `review_repair_loop_test`, `implement_result_usage_test`,
   `implement_spend_test`, `implement_retry_integration_test`, `capsule_checkout_test` and
   `capsule_checkout_shell_integration_test`.
6. `poly check` on the tree merged with main.
7. stratum-lint on the changed files (`bb lint:stratum-files`, whose autofix runs in place). clj-kondo.

### Results

On the tree merged with main 645febf059:

1. The three new namespaces: 18 tests, 108 assertions, no failure. The component tests take 0.0–3.1 ms each,
   the fastest of three runs in one JVM. The integration tests take 417 ms and 939 ms, which is why
   they are in `projects/miniforge`.
2. With the eight other namespaces: 140 tests, 606 assertions, no failure.
3. Each mutant fails tests, out of the new tests:
   1. Use the host pack without the byte check: 7 failures.
   2. Keep `:worktree` when no pack was built: 4 failures.
   3. Host git inherits the environment: 1 failure.
   4. Two failed hash-objects count as a match: 1 failure.
   5. Search results' files not checked: 1 failure.
   6. A catch that gives nil for anything, in the capsule's git: 3 failures.
   7. The same, in the host's git: 3 failures.
   8. Ignore an entry a status lists, on either side: 8 failures.
   9. Always use the host pack: 17 failures.
   10. Do not record the source in the output: 1 failure.
   11. Ignore git's exit code on the host: 1 failure.
   12. `governed?` from `:execution/execute-fn` alone: 2 failures.
   13. `context-source` from `:execution/execute-fn` alone: 1 failure.
   14. Reuse a cached governed pack instead of building it afresh: 2 failures.
   15. Take a recorded source instead of deciding again: 5 failures.
   16. No warning when the source changes to `:capsule`: 1 failure.
   17. The changed source not recorded: 1 failure.
   18. A governed pack kept in the context: 1 failure.
   19. An interrupt returned with the flag set read as a failed git: 1 failure.
   20. No deadline on a capsule probe: 1 failure.
   21. Count an untracked host file as a change: 1 failure.
   22. A capsule deadline of 0 or less taken: 2 failures.
   23. A host deadline of 0 or less taken: 2 failures.
   24. A governed entry takes the cached files when there are any: 1 failure.
   25. A host git ended at an interrupt read as a failed git: 1 failure.
   26. No deadline on a host probe: 1 failure.
   27. fsmonitor left on for host git: 1 failure.
   28. `(initial)` read as a commit: 2 failures.
   29. No `# branch.oid` line read as an empty commit: 3 failures.
   30. The source not written to the result's `:artifact`: 1 failure.
4. `poly check`: no error.
5. stratum-lint check, then `--fix` on a copy: no finding; the test files keep the layout the fix gives them.
   clj-kondo: no error or warning. The pre-commit hook passed on each commit.

## Deployment Plan

A new config file, `config/phase/implement-probes.edn`, ships with both deadlines; nothing needs setting. A governed
implement whose host worktree and capsule are not clean at the same commit, or whose pack's files differ from the
capsule's, now has no repository map, index or search results. It logs `:implement/context-from-capsule` at warn
level when that happens, on a later pass too when that pass's source changes to the capsule. A local run is
unchanged and runs no extra git.

## Size

MINIFORGE_PR_BUDGET_OVERRIDE: the lines past the 600-line budget fix Copilot's review findings on this PR's own change.

The PR is 720 reportable lines. It was 491 when Copilot reviewed 82fe6269a9. The lines added since fix its findings
on that head: the pack checked again before reuse (thread 5058759706), the returned interrupt (5058759720), the probe
deadline (5058759737), the clean host worktree (5058759748), and the integration test's real capsule hash
(5058759772). Then its findings on 4a0f7e4fc2: the pack built afresh on every governed entry (5059295048 and
5059295122), the files in scope read from the capsule on every entry (5059295062), one status per side for the
commit and cleanliness (5059295092), slingshot declared (5059295102), the source kept on the completed phase
(5059295139), fsmonitor off for host git (5059295157), and the host deadline
(5059295172).

## Related Issues/PRs

1. #3351 makes a governed run's DAG tasks governed. Its review found this mismatch in a governed A → B chain.
2. A context pack built inside the capsule, so a governed run keeps its repository index, is planned next.
3. A local run's cached files going stale after a pass changes them is a separate follow-up.

## Checklist

- [x] A governed implement builds a host context pack only when the host worktree and the capsule are clean at the
  same commit, and decides and builds it afresh on every entry
- [x] Its git probes in the capsule and the host worktree run within configured deadlines, and an interrupt
  propagates
- [x] Its files in scope come from the capsule on every entry, never from an earlier pass's cache
- [x] Which source it used is recorded, and a run with no index logs a warning from the catalog
- [x] Local mode is unchanged
- [ ] Every Copilot finding fixed or answered
