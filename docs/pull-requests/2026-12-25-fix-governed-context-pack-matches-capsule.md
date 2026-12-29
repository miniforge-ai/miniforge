<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(phase-software-factory): a governed implement builds no context pack from a stale host worktree

## Overview

A governed run's implement phase builds its context pack from the host worktree, and the pack's repository map
reaches the implementer as `:task/repo-map`. Since #3394 its files in scope come from the capsule's checkout, but the
pack still came from the host. In governed mode that worktree is a placeholder cut on the host, and the agent's work
happens in the capsule. When the two are at different commits, the agent was shown a map of files the capsule does
not hold. Implement now builds its context pack from the host worktree only when the host worktree and the capsule's
checkout are clean at the same commit, and uses it only when the bytes of the files it holds are the capsule's.
Otherwise it uses no pack. Clean means status lists no entry and the index marks no file skip-worktree or
assume-unchanged. A governed run decides this on every entry, as #3486 builds the pack on every round. It records
which source it used, and says so at warn level when it has none. Its git probes, in the capsule and in the host
worktree, run within deadlines set in `config/phase/implement-probes.edn`, each cut to the time the run has left.
A host probe ends by the run's deadline. A capsule probe's command is stopped by then, but the executor waits for the
runtime CLI up to its grace, about 12 s, longer.

## Motivation

Governed acquisition builds a host worktree first, then the capsule (`governed_environment/acquire!`). Implement's
`build-context-pack` indexes `:execution/worktree-path`, the host worktree. Since #3394, `resolve-existing-files`
reads a governed run's files in scope from the capsule's checkout and never takes the pack's `:existing-files`. The
pack's repository map still reaches the implementer as `:task/repo-map`.

The two differ in a governed DAG chain A → B. B's base branch is `task/A`, which exists only on the remote. The
host cannot cut B's placeholder from it, and `create-empty-worktree` falls back to the host's HEAD. B's capsule
clones `task/A`. B's agent was shown a map of the files from before A's work, while its capsule held A's work.
PR #3351 makes DAG tasks governed in a governed run, which makes this case reachable. A standalone governed run on
a host behind the remote had the same mismatch.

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
      filter that stalls for one, counts as a failure, so no pack. It runs with `release-executor/local-git-env`, as
      release's host git does: a git hook exports `GIT_DIR` and `GIT_WORK_TREE`, and a git that inherits them reads
      the hook's repository instead. It passes `-c core.fsmonitor=false`, as the worktree executor's
      `hook-free-git-args` does: the worktree shares the host checkout's config, and `status` would start the
      fsmonitor program it names. It sets `GIT_OPTIONAL_LOCKS=0`, so `status` does not write the refreshed index,
      which would run a `post-index-change` hook. After the call it checks the thread's interrupt flag:
      `run-bounded` sets it for an interrupt, and an interrupt during its cleanup after the deadline sets it on a
      timed-out result too. Either throws InterruptedException.
   3. Both catch every throwable with slingshot's `try+`, and give nil only for an ordinary failure. An Error, or an
      InterruptedException anywhere in the cause chain (an exec's own exception can wrap one), propagates through
      `resource-cleanup/fatal-cause` and `propagate!`, which sets the thread's interrupt flag again. This is the
      pattern the event-stream boundaries use. `deps.edn` gains `resource-cleanup`, and `slingshot`, which the
      component used without declaring it.
   4. `clean-commit` (layer 0): the commit a `git status --porcelain=v2 --branch` output names on its
      `# branch.oid` line, or nil when it lists any entry, names no commit (`(initial)`, or no such line), or git
      failed. One command gives both the commit and whether the checkout is clean, so a commit between two probes
      cannot pair one commit with another's status. `git-command` (layer 0) gives the command line that runs git
      with given arguments, each quoted, in a capsule, after `--no-optional-locks` and `--no-replace-objects`
      (item 6).
   5. `capsule-head` (layer 1): first `git ls-files -v` with `checkout/index-args`. An entry marked skip-worktree
      or assume-unchanged (`checkout/hides-file?`), whose edits status does not list, gives no commit, and so does
      a listing that fails. Then `clean-commit` of `git status` with `checkout/status-args`, whose options keep the
      capsule's config, `status.showUntrackedFiles` included, from hiding a change. An untracked file is an entry:
      a capsule with uncommitted changes holds more than its commit.
   6. `host-head` (layer 1): the same index check, then `clean-commit` of the status in the host worktree with
      `host-status-args`: `checkout/status-args` with `--untracked-files=no`. The pack's map counts lines in
      tracked files the pack does not hold, so a changed tracked file counts whether or not the pack holds it. The
      repository index lists HEAD's tree (`repo-index/build-index`), so an untracked file never reaches the pack
      and does not count.
   7. `pack-paths` (layer 0): the files whose contents a context pack holds, its files and its search results'
      files.
   8. `pack-matches-capsule?` (layer 1): runs `git hash-object --no-filters -- <paths>` in the capsule, through
      `git-command`, and then on the host, and compares the output. `--no-filters` gives the ids of the bytes on
      disk on each side, whatever either side's checkout filters did. A pack with no files matches. A failure on
      either side, a missing file included, does not. The host is hashed only once the capsule gave its ids, so a
      capsule that failed adds no host deadline.
   9. `context-source` (layer 2): `:worktree` for a run `capsule-checkout/capsule-target` gives no capsule for (a
      local run, whose worktree is its workspace), without running git. In governed mode, `:worktree` when both heads
      are known and equal, else `:capsule`. A commit either side cannot read counts as not equal, and the host is
      probed only when the capsule gives a commit, so a failed capsule probe adds no host deadline. Both heads are
      nil for a worktree with changes, so `:worktree` means both are clean at the same commit. Their tracked files
      then hold that commit's blobs, and can differ only by what checkout filters did, which
      `pack-matches-capsule?` checks for the pack's files.
2. `implement.clj`:
   1. `build-implement-task` decides the source on every entry, as #3486 builds the pack on every round, and builds
      the host pack only when `context-source` gives `:worktree`. A probe that failed on one pass does not keep the
      pack away on the next. A local run's source is `:worktree` with no git. A run is governed when
      `capsule-checkout/capsule-target` gives a capsule, the test `resolve-existing-files` uses, so the record
      matches where the files came from. A governed run uses that pack only when `pack-matches-capsule?`. A
      governed run with no pack, because it was not allowed, could not be built or did not match, records
      `:capsule` and has no `:task/repo-map`. Its files in scope come from the capsule's checkout either way
      (`resolve-existing-files`). It returns the source as `:context-source`.
   2. `enter-implement` records the source as `:execution/context-source`, which only keeps the warning from
      repeating. When the source becomes `:capsule`, on the first attempt or a later one, it logs
      `:implement/context-from-capsule` at warn level, with its text from the catalog, and records the new source.
      The result's output and its `:artifact` carry `:code/context-source`. `response/success` sets `:artifact` to
      the output, so a curated result has both, and on completion the phase keeps `lightweight-curated-artifact`
      of the `:artifact`.
3. `config/phase/messages/en-US.edn`: `:implement/context-from-capsule`, which says no context pack from the host
   worktree matches the capsule's workspace, so implement has no repository map.
4. `implement_probes_config.clj` (new) and `config/phase/implement-probes.edn` (new):
   `:implement/capsule-git-timeout-ms` and `:implement/host-git-timeout-ms`, 60000 each, checked when the namespace
   loads against a schema that requires both and requires a whole number from 1 to `Integer/MAX_VALUE` for each, as
   gate's `timeouts_config` checks its read deadline. `deps.edn` gains `config`.
5. `workflow/interface/checkout.clj` (new): a public boundary for `dag-one-task`'s `status-args`, `index-args` and
   `hides-file?`, which `verified-tree?` checks a DAG landing with. The stratum autofix labelled its three
   definitions layer 0. `dag_one_task.clj`'s `status-args` gains three options (item 7).

6. After Copilot's review of 3a25f33c39 (review 6516556496):
   1. The capsule probes run git with `--no-optional-locks` (thread PRRT_kwDOQ8eOgc7JKi01). It is git's form of
      `GIT_OPTIONAL_LOCKS=0`, which host git already sets, and keeps `status` from writing the refreshed index.
      Writing it runs a `post-index-change` hook, which an earlier implement round can install in the capsule's
      checkout, and the hook could change the checkout after status read it clean. The option needs git 2.15 or
      later. The task images build from the bundled Dockerfiles; read from the local images, `task-runner`
      (Alpine 3.19) has git 2.43.7 and `task-runner-clojure` has 2.53.0.
   2. `host-status-args` (layer 0) is `checkout/status-args` with `--untracked-files=normal` replaced by `=no`
      (thread PRRT_kwDOQ8eOgc7JKi1C). The host's status then passes `-c core.fileMode=true` and
      `--ignore-submodules=none`, as the capsule's does, so a config that hides a file mode change or a submodule
      at another commit does not read as clean.
   3. `pack-matches-capsule?` hashes on the host only after the capsule gave its ids (thread
      PRRT_kwDOQ8eOgc7JKi1O).
   4. Replacement refs (thread PRRT_kwDOQ8eOgc7JKi1r). A `refs/replace` ref makes git read another commit's
      objects for an id. The capsule probes pass `--no-replace-objects`; the capsule's files are read from its
      checkout, not through objects. This round had `host-head` refuse a replacement ref. Item 9 replaces that:
      once #3569 made repo-index's git pass `--no-replace-objects`, the host's git passes it too.
   5. The integration test's repositories are made with `git init --template=` and deleted with
      `isolation-support/delete-tree!`, which deletes a link as a link (thread PRRT_kwDOQ8eOgc7JKi0H). Its own
      `delete-tree!`, a `file-seq` walk, entered a linked directory, and `git init` copied the developer's
      `init.templateDir`, which can hold one, as `2026-10-04-fix-isolation-fixture-symlink-delete.md` records for
      the isolation fixture.
7. After Copilot's review of a177e99fa3 (review 6517335684):
   1. `dag-one-task`'s `status-args`, which `checkout/status-args` re-exports, gains `-c core.symlinks=true`,
      `-c core.trustctime=true` and `-c core.checkStat=default` (threads PRRT_kwDOQ8eOgc7JMIMG and
      PRRT_kwDOQ8eOgc7JMIMm). The capsule's status and the host's (`host-status-args`) take them from it. On main,
      `verified-tree?` checks a DAG landing with the same `status-args`, so the landing check takes them too.
   2. With `core.symlinks=false` in the config, git checks a tracked link out as a plain file holding its target,
      and status reads it as clean. With the option, status lists it as a type change. On a filesystem without
      links, every tracked link then reads as a change, so the probes and the landing check fail closed there.
   3. `core.trustctime=false`, or `core.checkStat=minimal`, leaves a file's ctime out of status's comparison, so an
      edit that keeps the file's size and modification time reads as clean. With the two options, status compares
      it.
   4. The capsule's hash of the pack's files needs no separate link check. repo-index leaves out every path that
      is a link on the host's disk, so with the host's status clean every pack path is a regular file in HEAD. The
      capsule's status, also clean, lists a link where HEAD has a regular file as a type change, and a path under
      a linked directory as deleted. So `hash-object` reads a regular file in the checkout.
   5. `host-head` refused a `GIT_REPLACE_REF_BASE` that does not end in `/` (thread PRRT_kwDOQ8eOgc7JMIMW). Item
      9 removes that check with the refusal in item 6.4.
   6. Both probe deadlines are capped at `Integer/MAX_VALUE` ms (thread PRRT_kwDOQ8eOgc7JMIMk), as phase-opsv's
      `http_schema` caps `TimeoutMillis`. `run-bounded` adds the deadline to the current time after git starts.
      With a value near `Long/MAX_VALUE` that sum overflows and throws, and the git it started is not stopped.
8. After Copilot's review of 61bc5fad87 (review on that head, threads PRRT_kwDOQ8eOgc7JNoUh and
   PRRT_kwDOQ8eOgc7JNoUM):
   1. `git-command` and `host-git` pass `--work-tree=.`. When the repository's config sets `core.worktree`, git
      takes the working tree from it, not from the directory it runs in. A capsule whose config named a clean copy
      of its commit read as clean while its own checkout differed. With real git, status lists such an edit only
      with `--work-tree=.`. On the host the option makes status read the files under the worktree path, which
      repo-index reads.
   2. `pack-at-capsule-commit?` (new) runs after the pack is built and its files' bytes compared. `context-source`
      checks both checkouts before the scan, and the scan resolves HEAD and reads the host's files again. So both
      are probed again: each must still be clean at one commit, and the scanned tree, the index's `:tree-sha`,
      must be that commit's tree (`git --no-replace-objects rev-parse --verify <commit>^{tree}`). A host that
      moves or changes during the scan gives no pack. Each governed round that gets a pack runs two more capsule
      commands and three more host git commands (four before item 9).
   3. The capsule can change after this probe, as after any other: its agent works there. No check closes that,
      so the map describes the commit as of the last probe.
   4. The stratum autofix moved the component test's `host-pack` to layer 1, since it names the new `tree-sha`,
      and `test-each-capsule-probe-takes-no-optional-lock-and-no-replacement`, which uses it, to layer 2.
9. After merging main 91a379cf0d, which brings #3569 and #3525:
   1. `host-git` passes `--no-replace-objects`, after `--work-tree=.`. #3569 made repo-index's git pass it, and the
      capsule probes already did. So the host's index listing, status, hashes and `rev-parse` of the commit's tree
      read the commits and trees the ids name, as the scan and the capsule do. `pack-at-capsule-commit?`'s
      `rev-parse` no longer names the option itself.
   2. `host-head` no longer checks for replacement refs, and `replace-ref-base` and `process-env` are removed. A
      replacement ref, under `refs/replace/` or under an inherited `GIT_REPLACE_REF_BASE`, changes nothing the
      pack reads. This replaces items 6.4 and 7.5.
10. After Copilot's review of 0f6a278c21 (review on that head, threads PRRT_kwDOQ8eOgc7JlnmJ and
    PRRT_kwDOQ8eOgc7Jlnmo):
    1. `capsule-head` counts the capsule's hidden index entries in the capsule. `hidden-count-command` (new) pipes
       the `ls-files -v` listing through `grep -c` there, so one number comes back and the listing does not cross
       the transport. Status runs only when that number is 0. A git that exits non-zero, after part of the listing
       too, adds a counted line, and a grep that is missing or fails makes the command exit non-zero, so neither
       gives a map. `host-head`'s listing is unchanged: the host runs its git directly.
    2. Every task image has a grep that takes `-c` and `-e`: busybox's in the Alpine images (`:default` and
       `:minimal`), GNU grep in `:clojure`, which is Ubuntu-based. The command ran in the two Alpine images from
       the local store, with `--pull=never --network=none`; Testing Plan item 9 lists what it printed. The
       `:clojure` image is not in the local store and was not run.
    3. `pack-matches-capsule?`'s docstring says what it compares: the host files' bytes, read again at the time of
       the check, with the capsule's ids.
11. After Copilot's review of bed2193cb9 (threads PRRT_kwDOQ8eOgc7JzkDR, PRRT_kwDOQ8eOgc7JzkCt and
    PRRT_kwDOQ8eOgc7JzkDf):
    1. `hidden-count-command`: when git fails after printing part of a line, the command prints a line feed before
       `! git failed`, so the marker is a line of its own and is counted. Before, it was appended to the partial
       line, where grep's pattern for it does not match, and the count could be 0.
    2. Each git probe's deadline, in the capsule (`capsule-git`) and on the host (`host-git`), is now cut to the
       run's deadline, `:execution/time-limit`'s `:deadline-ms` (N11 §2.2). `probes-config/probe-timeout-ms` (new)
       cuts the configured deadline to the time left, less `release-executor/drain-grace-ms`, which `run-bounded` can
       take after its timeout, so a host probe ends by the run's deadline. In the capsule the supervisor stops the
       command at its deadline, but the executor waits for the runtime CLI 10 s longer (`host-grace-ms`) and then
       up to 2 s to stop it, as for every capsule command, verify's test run included. So a stalled runtime can hold
       the step up to 12 s past the probe's deadline, which falls 2 s before the run's: about 10 s past the run's
       deadline, once per round, since no later probe starts then. Fitting that grace inside the deadline is an
       executor change for every caller, a follow-up. A run with no deadline keeps the configured one. With no time
       left the probe does not start and gives nil, so there is no commit and no pack, as for a git that fails. `context-source`,
       `pack-matches-capsule?` and `pack-at-capsule-commit?` read the deadline from the context and pass it to
       `capsule-head`, `host-head` and each probe, and each probe reads the clock when it starts.
    3. `host-head` still reads its index listing as before; the reply on PRRT_kwDOQ8eOgc7JzkDf says why.

A governed run whose host worktree and capsule are at different commits has no repository map in implement. A
context pack built inside the capsule is the follow-up that restores it.

The merge with main after #3486 took that PR's cache removal. #3486 builds the pack and reads the files in scope on
every round, and the task no longer carries `:task/repo-index` or `:task/context-pack`. This PR's earlier handling of
a cached governed pack and cached files went with the cache, and `resolve-existing-files` is main's, whose capsule
branch comes first.

## Testing Plan

1. JVM, `components/phase-software-factory`, new `implement_context_source_test`. The capsule is a fake
   `:execution/execute-fn` that answers as `dag-executor/execute!` does, `git ls-files -v` and the capsule reader's
   `sh -c` script included. The host worktree's git is a stub of `host-git`, and the context pack a fake in the
   shape `context-pack/->pack-context` gives. A governed context sets `:execution/mode :governed`. The guidance
   addendum, which parses the standards pack on every entry, is stubbed; no test reads it.
   1. A local run is `:worktree`, and no git runs.
   2. `pack-paths` gives a pack's files and its search results' files, each once, files first.
   3. `enter-implement`: the context carries `:execution/context-source :capsule`, the output carries
      `:code/context-source :capsule`, and the warning is logged once with catalog text. `:leave` completes the
      phase, and its `:artifact` carries `:code/context-source :capsule`. A later attempt with the source recorded
      logs nothing. A later pass that recorded `:worktree`, with the capsule now at another commit, logs a second
      warning and records `:capsule`.
   4. `host-head` runs git through a stub of `run-bounded`: with the env `release-executor/local-git-env` gives,
      stubbed to a marker, `GIT_OPTIONAL_LOCKS=0` in its extra env, `-c core.fsmonitor=false` first, a status with
      `-c core.fileMode=true`, `--ignore-submodules=none` and `--untracked-files=no`, and
      `:implement/host-git-timeout-ms`. `clean-commit` gives a clean status's commit, and nil for a listed entry,
      `(initial)`, no `# branch.oid` line, empty output and nil.
   5. An A → B chain: the host worktree at the host's commit, the capsule at task A's. `:capsule`, no host pack is
      built, the task has no `:task/repo-map`, and the file shown is the capsule's, read by the capsule reader.
   6. A host worktree at the clean capsule's commit: `:worktree`, the pack is built, and the task has its map.
   7. Not equal: a host worktree git cannot read, as a placeholder with no base commit; a capsule whose status
      fails; a capsule with a changed file or an untracked one; a capsule exec that throws; a host worktree whose
      status shows a changed tracked file. The capsule's status runs with `--untracked-files=normal`.
   8. A file the index hides: a capsule entry marked `S` (skip-worktree) or `h` (assume-unchanged), a host entry
      marked `S`, and a host listing that fails each give `:capsule`. The fake capsule answers the index probe
      with the count `hidden-count-command` prints.
   9. A capsule probe that gives no commit: `:capsule`, and no host git runs.
   10. A capsule probe that the executor stopped at its deadline (exit 124, `:timed-out?`) gives `:capsule`, and
       every probe passed `:timeout-ms` equal to the configured deadline. A host git `run-bounded` stopped at its
       deadline gives no commit, and so does one that exits non-zero, whatever it printed.
   11. A recorded source is decided again: a recorded `:worktree` after the capsule moved to another commit gives
       `:capsule` and no pack; a recorded `:capsule` with both sides now clean at one commit gives `:worktree` and a
       built pack; a recorded `:worktree` with the capsule's file bytes changed gives `:capsule`.
   12. A host worktree at the capsule's commit whose file hashes differently: the pack is built and not used,
       `:capsule`, no map, and the capsule ran `git hash-object --no-filters -- 'src/a.clj'` after the capsule
       options. A hash-object that fails on the host, in the capsule, or on both is no match. A capsule whose
       hash-object fails: the host is not hashed. A pack that could not be built: `:capsule`, no map.
   13. A run with an execute-fn but no governed mode, whose files `capsule-checkout/capsule-target` reads from the
       host: `:worktree`, its pack used, and no git in the capsule.
   14. An interrupt, as the cause of an ex-info from the capsule exec or from the host's `run-bounded`, propagates
       with the thread's flag set. So do a capsule exec that returns a result with the flag set, a host git
       `run-bounded` ended at an interrupt, and a host git `run-bounded` stopped at its deadline with the flag set
       during its cleanup. A `StackOverflowError` from either propagates. An ordinary exception from the host's git
       gives nil.
   15. The host's git carries `--no-replace-objects`, after `--work-tree=.`.
   16. Every capsule git a probe runs, `ls-files`, `status` and `hash-object`, starts with
       `git '--no-optional-locks' '--no-replace-objects'`.
   17. The host's status and the capsule's carry `-c core.symlinks=true`, `-c core.trustctime=true` and
       `-c core.checkStat=default`.
   18. Item 1.16's capsule commands, and the host's git, carry `--work-tree=.`.
   19. Both checkouts clean at one commit, then, while the pack is built: the host moves to another commit, a host
       file changes, the capsule moves to another commit, the capsule's file changes, or the scan reads another
       tree. Each gives a pack built and not used, and `:capsule`.
   20. The count command, run by `sh -c` as the capsule runs it, over a listing that prints part of an `ls-files -v`
       line (`H src/pa`, no line feed) and exits 1: it prints `1` and exits 0.
   21. A run 5 s from its deadline after the drain grace: every probe, in the capsule and on the host, gets more
       than 4000 ms and at most 5000. With less time left than the drain grace, no probe starts and the source is
       `:capsule`. Past the deadline: `:capsule`, no pack built, and no capsule probe ran. With no deadline, items
       1.4 and 1.10 give the configured deadlines.
2. JVM, `components/phase-software-factory`, new `implement_probes_config_test`: the shipped
   `implement-probes.edn` is the value loaded, both deadlines positive whole numbers. Deadlines of 1, and of
   `Integer/MAX_VALUE`, are taken. For each key, the other set: missing, 0, -1, 1.5, a string, nil and
   `Integer/MAX_VALUE` + 1 are refused.
3. JVM, `projects/miniforge`, new `implement_context_source_integration_test`, with real git repositories in temp
   directories, hooks off, deleted after. Its git runs with `release-executor/local-git-env`, so a hook's
   `GIT_DIR` cannot point it at the calling repository. The host repository and a capsule checkout hold the same
   src/a.clj and src/b.clj. The capsule fake answers a clean `git status` and a `git ls-files -v` with no flag at a
   given commit, and runs every other command, `git hash-object` and the capsule reader's script included, with
   `sh -c` in that checkout. With no commit given, it runs status and ls-files there too. Each test spawns git and
   sh several times, so it sits with the project's tests.
   1. `host-head` reads the repository's commit, still with an untracked file added. It gives nil with
      `core.fileMode=false` set and a tracked file's executable bit changed, and the commit again once the bit is
      back. It gives nil after a tracked file is changed, for a tracked file marked assume-unchanged and changed,
      for a directory that is not a repository, and for a repository with no commit, whose status names the
      commit `(initial)`.
   2. Through `build-implement-task` with the real `host-head`, context pack and capsule hash: the capsule at the
      host's commit with the same bytes gives the host pack's map; after the capsule's src/a.clj changes while its
      status still reads clean, the pack is built and not used; the capsule at task A's commit gives no host pack
      and the capsule checkout's file; and with the capsule's file restored and the host's src/b.clj changed, which
      the pack does not hold, no pack is built.
   3. A capsule repository run through the fake with no commit: `capsule-head` gives its commit when clean, and nil
      with `status.showUntrackedFiles=no` set and an untracked file, and for a file marked skip-worktree and
      changed.
   4. A capsule repository whose index a status would refresh, an mtime the index did not record, with a
      `post-index-change` hook through `core.hooksPath`: `capsule-head` gives its commit and the hook does not run.
   5. The fixture, under a global config (`GIT_CONFIG_GLOBAL`) whose `init.templateDir` holds `hooks` as a link to
      an outside directory: the host repository's `.git/hooks` is not a link. With a link in the capsule checkout
      to that directory, the fixture deletes the link and both trees, and the file in the outside directory is
      kept.
   6. A replacement ref that gives the checked-out commit another tree, first under `refs/replace/`, then under
      `refs/other/` with `GIT_REPLACE_REF_BASE=refs/other/` in the environment every git here starts from:
      `host-head` gives the commit, and through `build-implement-task` the host pack is built and used. A git
      run without `--no-replace-objects` reads the replacement's tree in each case.
   7. `host-head` gives nil with `core.trustctime=false`, and with `core.checkStat=minimal`, after an edit to
      src/b.clj that keeps its size and modification time, made after an index refresh and a second boundary.
      It gives the commit again once the edit is undone.
   8. A tracked link on disk: `host-head` gives the commit. With `core.symlinks=false` and the link replaced by a
      plain file holding its target: nil.
   9. A repository whose `core.worktree` names a clean copy of its commit, with an edit in the repository's own
       checkout: `capsule-head` and `host-head` give nil.
   10. Through `build-implement-task`: a host commit made while the pack is built, of the same tree, gives a pack
       built and not used.
   11. A capsule repository run through `sh -c` with a set PATH: the index probe prints `0` when clean, and
       `capsule-head` gives the commit through a git wrapper that passes every call on. It gives nil through a
       wrapper that prints one listing line and exits 1 for `ls-files`, with no grep on the PATH, and with a grep
       first on the PATH that prints `0` and exits 2. With one entry marked skip-worktree and one assume-unchanged,
       the probe prints `2`.
4. JVM, `projects/miniforge`, main's `dag_combined_output_integration_test`, one new test for the landing check:
   with `core.trustctime=false` and an edit to README.md that keeps its size and modification time, the task's
   work lands unmarked.
5. Mutants, each run against the three new namespaces, and 42–44 against `dag_combined_output_integration_test`
   too:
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
   14. Take a recorded source instead of deciding again.
   15. No warning when the source changes to `:capsule`.
   16. The changed source not recorded.
   17. An interrupt returned with the flag set read as a failed git, in the capsule.
   18. No deadline on a capsule probe.
   19. Count an untracked host file as a change.
   20. A capsule deadline of 0 or less taken.
   21. A host deadline of 0 or less taken.
   22. The thread's flag not checked after host git.
   23. No deadline on a host probe.
   24. fsmonitor left on for host git.
   25. `(initial)` read as a commit.
   26. No `# branch.oid` line read as an empty commit.
   27. The source not written to the result's `:artifact`.
   28. Optional locks left on for host git.
   29. No index check in the capsule.
   30. No index check on the host.
   31. A host index listing that fails read as clean.
   32. The capsule's status run without `checkout/status-args`.
   33. The host probed when the capsule gives no commit.
   34. Optional locks taken by the capsule probes.
   35. Replacements read by the capsule probes.
   36. The host status without `host-status-args`, as before this round.
   37. The host hashed after the capsule's hash failed.
   38. `GIT_REPLACE_REF_BASE` ignored. Its code is removed in Changes item 9.
   39. No replacement ref check on the host. Its code is removed in Changes item 9.
   40. The fixture's `git init` copies the template.
   41. The fixture deletes with a `file-seq` walk.
   42. No `core.symlinks=true` in `status-args`.
   43. No `core.trustctime=true` in `status-args`.
   44. No `core.checkStat=default` in `status-args`.
   45. A `GIT_REPLACE_REF_BASE` without a trailing `/` taken. Its code is removed in Changes item 9.
   46. No upper bound on the capsule deadline.
   47. No upper bound on the host deadline.
   48. No `--work-tree=.` in the capsule's git.
   49. No `--work-tree=.` in the host's git.
   50. No check after the scan.
   51. The scanned tree not compared.
   52. The host not probed after the scan.
   53. The capsule not probed after the scan.
   54. No `--no-replace-objects` in the host's git.
   55. No `|| echo '! git failed'` in the count command.
   56. No `test $? -le 1` in the count command.
   57. Only `S` counted, not the lower-case letters assume-unchanged gives.
   58. `capsule-head` takes any count, not only `0`.
   59. `test $? -le 1` replaced by `true` in the count command.
   60. The failure marker printed with no line feed before it.
   61. A probe's deadline not cut to the run's.
   62. The drain grace not taken from the time left.
   63. A probe started with no time left, with a deadline of 1 ms.
6. With `implement_test`, `implement_retry_test`, `review_repair_loop_test`, `implement_result_usage_test`,
   `implement_spend_test`, `implement_retry_integration_test`, `capsule_checkout_test`,
   `capsule_checkout_shell_integration_test` and `implement_round_files_test`, from #3486.
7. `poly check` on the tree merged with main.
8. stratum-lint on the changed files (`bb lint:stratum-files`, whose autofix runs in place). clj-kondo.
9. The count command, as `hidden-count-command` builds it, run with `sh -c` in two task images from the local store,
   each with `podman run --rm --pull=never --network=none`:
   1. `:minimal`, `docker.io/miniforge/task-runner:latest` (BusyBox 1.36.1 grep, git 2.43.7), in a repository with
      two files: clean, it printed `0`; with one entry marked skip-worktree and one assume-unchanged, `2`; through a
      git that prints one listing line and exits 1, `1`. Each exited 0. Through a grep that prints `0` and exits 2,
      it printed `0` and exited 1.
   2. `:default`, the pinned Alpine (BusyBox 1.38.0 grep, no git): it printed `1` and exited 0, so a capsule with
      no git gives no map. Given four lines starting `H`, `S`, `h` and `!`, its grep counted 3.
   3. `:clojure` is not in the local store and was not run.

### Results

On the tree merged with main c9aa09b48a:

1. The three new namespaces: 20 tests, 116 assertions, no failure. The component tests take 0.0–2.5 ms each,
   the fastest of three runs in one JVM. The integration tests take 252 ms and 631 ms, which is why
   they are in `projects/miniforge`.
2. With the nine other namespaces: 143 tests, 616 assertions, no failure.
3. After Copilot's review of 3a25f33c39, on 3a25f33c39 with this round's changes: all 45
   `components/phase-software-factory` test namespaces and the integration namespace, 429 tests, 2290 assertions,
   no failure. The new namespaces now hold 17, 6 and 2 tests. The component tests take 0.1–4.5 ms each, the
   fastest of three runs in one JVM; the integration tests take 90–645 ms and spawn git.
4. Each mutant fails tests, out of the new tests. Mutants 1–33 ran on the tree merged with main c9aa09b48a, 34–41
   on 3a25f33c39 with that round's changes, and 42–47 on a177e99fa3 with the last round's (item 7):
   1. Use the host pack without the byte check: 7 failures.
   2. Keep `:worktree` when no pack was built: 4 failures.
   3. Host git inherits the environment: 1 failure.
   4. Two failed hash-objects count as a match: 1 failure.
   5. Search results' files not checked: 1 failure.
   6. A catch that gives nil for anything, an interrupt or an Error too, in the capsule's git: 3 failures.
   7. The same, in the host's git: 4 failures.
   8. Ignore an entry a status lists, on either side: 9 failures.
   9. Always use the host pack: 22 failures.
   10. Do not record the source in the output: 1 failure.
   11. Ignore git's exit code on the host: 1 failure.
   12. `governed?` read from `:execution/execute-fn` alone, not from `capsule-checkout/capsule-target`: 2 failures.
   13. `context-source` builds its capsule from `:execution/execute-fn` alone, without the governed mode: 1 failure.
   14. Take a recorded source instead of deciding again: 6 failures.
   15. No warning when the source changes to `:capsule`: 1 failure.
   16. The changed source not recorded: 1 failure.
   17. An interrupt returned with the flag set read as a failed git, in the capsule: 1 failure.
   18. No deadline on a capsule probe: 1 failure.
   19. Count an untracked host file as a change: 1 failure.
   20. A capsule deadline of 0 or less taken: 2 failures.
   21. A host deadline of 0 or less taken: 2 failures.
   22. The thread's flag not checked after host git: 2 failures.
   23. No deadline on a host probe: 1 failure.
   24. fsmonitor left on for host git: 1 failure.
   25. `(initial)` read as a commit: 2 failures.
   26. No `# branch.oid` line read as an empty commit: 3 failures.
   27. The source not written to the result's `:artifact`: 1 failure.
   28. Optional locks left on for host git: 1 failure.
   29. No index check in the capsule: 3 failures.
   30. No index check on the host: 3 failures.
   31. A host index listing that fails read as clean: 1 failure.
   32. The capsule's status run without `checkout/status-args`: 2 failures.
   33. The host probed when the capsule gives no commit: 1 failure.
   34. Optional locks taken by the capsule probes: 3 failures, the real index hook's test among them.
   35. Replacements read by the capsule probes: 2 failures.
   36. The host status without `host-status-args`: 3 failures, the real executable bit's test among them.
   37. The host hashed after the capsule's hash failed: 1 failure.
   38. `GIT_REPLACE_REF_BASE` ignored: 2 failures.
   39. No replacement ref check on the host: 4 failures.
   40. The fixture's `git init` copies the template: 1 failure.
   41. The fixture deletes with a `file-seq` walk: 1 failure.
   42. No `core.symlinks=true` in `status-args`: 3 failures, the real link's test among them.
   43. No `core.trustctime=true` in `status-args`: 4 failures, the host's and the landing check's real edits among
       them.
   44. No `core.checkStat=default` in `status-args`: 3 failures, the host's real edit among them.
   45. A `GIT_REPLACE_REF_BASE` without a trailing `/` taken: 5 failures.
   46. No upper bound on the capsule deadline: 1 failure.
   47. No upper bound on the host deadline: 1 failure.
5. `poly check`: no error; warning 207, model-gateway unused in the miniforge project, is main's.
6. stratum-lint (`bb lint:stratum-files`): no finding. Its autofix put this round's two new component tests in
   layer 1. An earlier draft kept the capsule options in a separate definition, which made `context-source` the
   file's fourth layer (SL003); they are written in `git-command` instead. clj-kondo: no error or warning. The
   pre-commit hook passed on each commit.
7. After Copilot's review of a177e99fa3, on a177e99fa3 with this round's changes:
   1. The 45 `components/phase-software-factory` test namespaces, both integration namespaces and
      `dag_delivered_run_test`: 470 tests, 2450 assertions, no failure. The three new namespaces: 26 tests, 166
      assertions.
   2. The fastest of three runs in one JVM: the new component tests take 0.1–2.5 ms each. The new link test takes
      559 ms, the replacement test 654 ms, and the landing check's test 1893 ms, since it waits for a second
      boundary. All three spawn git and are in `projects/miniforge`.
   3. After the mutants, with the source restored: 0 failures.
   4. `poly check`: no error; warning 207 is main's.
   5. stratum-lint: its autofix put the integration test's new `edit-keeping-stat!` in layer 1, since it calls the
      file's `git!`. clj-kondo and markdownlint: no finding.
   6. `git merge-tree` of this head with #3525's head 53ebf23e82, which also changes `dag_one_task.clj`, and with
      main 2017edd160: no conflict.
8. After Copilot's review of 61bc5fad87, on 61bc5fad87 with this round's changes, merged with main ddba4adb29:
   1. The 45 `components/phase-software-factory` test namespaces, both integration namespaces and
      `dag_delivered_run_test`: 480 tests, 2514 assertions, no failure. The three new namespaces: 28 tests, 186
      assertions.
   2. The fastest of three runs in one JVM: the new component test takes 0.7 ms. The new `core.worktree` test
      takes 263 ms and spawns git, so it is in `projects/miniforge`; the chain test with its new case takes 974 ms.
   3. Mutants 48–53 each fail tests: 48, 3 failures; 49, 2; 50, 12; 51, 2; 52, 8; 53, 8. With the source restored,
      0 failures.
   4. `poly check`: no error; warning 207 is main's.
   5. stratum-lint: no finding, after the relabel in Changes item 8.4. clj-kondo and markdownlint: no finding.
9. With Changes item 9, on 97dcb3074e: the fix 1cb934180b merged with main 95763cf77b, then with main 0674a64f7b.
   Neither merge resolved a conflict; `git show --remerge-diff` of each prints nothing.
   1. All `components/phase-software-factory` and `components/repo-index` test namespaces, both integration
      namespaces, `dag_delivered_run_test`, `dag_one_task_test`, `dag_one_task_config_test`,
      `scanner_git_env_integration_test` and git-env's `interface_test`, 57 namespaces: 562 tests, 14016
      assertions, no failure. The three new namespaces: 27 tests, 178 assertions.
   2. In three runs in one JVM, the component tests take 0.1–1.1 ms. The rewritten replacement-ref test takes
      837–915 ms and spawns git, so it stays in `projects/miniforge`.
   3. Mutants 42–44 and 46–54 each fail tests: 42, 3 failures; 43, 4; 44, 3; 46, 1; 47, 1; 48, 3; 49, 3; 50,
      12; 51, 2; 52, 8; 53, 8; 54, 3. Mutant 49 was rewritten for the host's new argv. With the source restored,
      0 failures. Mutants 38, 39 and 45 are not run: Changes item 9 removes their code.
   4. `poly check`: no error; warning 207 is main's. `bb check:bb-classpaths` passes.
   5. stratum-lint: no finding and no relabel. clj-kondo: no finding. The pre-commit hook passed on 1cb934180b.
10. After Copilot's review of 0f6a278c21, on 0f6a278c21 with Changes item 10:
    1. The 44 `components/phase-software-factory` test namespaces, the three integration namespaces,
       `dag_delivered_run_test` and `dag_combined_output_integration_test`, 49 namespaces: 493 tests, 2575
       assertions, no failure. The three new namespaces: 28 tests, 185 assertions.
    2. In three runs in one JVM, the new count test takes 597–695 ms and spawns git and `sh`, so it is in
       `projects/miniforge`. Two unchanged integration tests that now run the count command in a real shell, the
       index hook's and the index flags', take 163–192 ms and 247–253 ms.
    3. Mutants 55–58 each fail tests: 55, 1 failure; 56, 4; 57, 1; 58, 4. With the source restored, 0 failures.
    4. stratum-lint: no finding and no relabel. clj-kondo: no finding.
    5. Merged with main 8cf252aefa in d3a2e20a87: the same 49 namespaces, 493 tests, 2575 assertions, no failure.
       `poly check`: no error; warning 207 is main's. `git show --remerge-diff` of the merge prints nothing, and
       cljfmt changes no line of this PR's Clojure files.
    6. With the grep row (Testing Plan item 3.11) and mutant 59, on 1e1ebd714b: the three new namespaces and
       `dag_combined_output_integration_test`, 60 tests, 271 assertions, no failure. The count test takes 772–833 ms
       in three runs. Mutants 55–59 each fail tests: 55, 1 failure; 56, 4; 57, 1; 58, 4; 59, 1, the new row. With
       the source restored, 0 failures.
    7. Merged with main 022dde6d3a in 97dab39c38, after #3434 changed `dag_one_task.clj`: the same 49 namespaces,
       494 tests, 2577 assertions, no failure. `dag_one_task_test`, `dag_one_task_config_test`,
       `dag_combined_output_test`, `dag_landing_snapshot_test` and `dag_merge_git_test`: 27 tests, 158 assertions, no
       failure. `poly check`: no error; warning 207 is main's. `git show --remerge-diff` of the merge prints nothing,
       and cljfmt changes no line of this PR's Clojure files.
11. After Copilot's review of bed2193cb9, on bed2193cb9 with Changes item 11:
    1. The 44 `components/phase-software-factory` test namespaces and the three integration namespaces, 47
       namespaces: 454 tests, 2441 assertions, no failure. The three new namespaces: 30 tests, 193 assertions.
    2. In three runs, the count row (Testing Plan item 1.20) takes 14–16 ms with one `sh`, so it is a component
       test. The deadline test (item 1.21) takes 0.2–0.6 ms.
    3. Mutants 60–63 each fail tests: 60, 1 failure; 61, 1; 62, 2; 63, 3. With the source restored, 0 failures.
    4. stratum-lint: no finding and no relabel. clj-kondo: no finding. The cljfmt check: no change.

## Deployment Plan

A new config file, `config/phase/implement-probes.edn`, ships with both deadlines; nothing needs setting. A governed
implement whose host worktree and capsule are not clean at the same commit, or whose pack's files differ from the
capsule's, now has no repository map. It logs `:implement/context-from-capsule` at warn
level when that happens, on a later pass too when that pass's source changes to the capsule. A local run is
unchanged and runs no extra git. Near the run's deadline a probe gets only the time left, less the drain grace; with
none left it does not start, and implement goes on without the host's pack.

The landing check shares `status-args`. A DAG checkout with a tracked link kept as a plain file, or with an edit that
keeps a file's size and modification time, no longer counts as one task's verified tree, and its work lands
unmarked. On a filesystem without links, any checkout with a tracked link lands unmarked.

## Size

MINIFORGE_PR_BUDGET_OVERRIDE: the lines past the 600-line budget fix Copilot's review findings on this PR's own change.

The PR is 1236 reportable lines. It was 491 when Copilot reviewed 82fe6269a9. The lines added since fix its findings
on that head: the pack checked again before reuse (thread 5058759706), the returned interrupt (5058759720), the probe
deadline (5058759737), the clean host worktree (5058759748), and the integration test's real capsule hash
(5058759772). Then its findings on 4a0f7e4fc2: the pack built afresh on every governed entry (5059295048 and
5059295122), the files in scope read from the capsule on every entry (5059295062), one status per side for the
commit and cleanliness (5059295092), slingshot declared (5059295102), the source kept on the completed phase
(5059295139), fsmonitor off for host git (5059295157), and the host deadline (5059295172). Then its findings on
e475fba2bf: optional locks off for host git (5059848616), the interrupt after a host deadline (5059848634), the
capsule status's untracked files (5059848649), index entries that hide a change (5059848667), no host probe when
the capsule gives no commit (5059848673), and the integration test's git environment (5059848687). The merge with
main after #3486 removed this PR's cache handling. Then its findings on 3a25f33c39, 158 lines with their tests, most
of them integration tests that run real git: the fixture's link-safe delete and template-free init
(PRRT_kwDOQ8eOgc7JKi0H), no optional locks in the capsule (PRRT_kwDOQ8eOgc7JKi01), the host status's options
(PRRT_kwDOQ8eOgc7JKi1C), no host hash after a failed capsule hash (PRRT_kwDOQ8eOgc7JKi1O), and replacement refs
(PRRT_kwDOQ8eOgc7JKi1r). Then its findings on a177e99fa3, 122 lines with their tests: the link and stat options
(PRRT_kwDOQ8eOgc7JMIMG and PRRT_kwDOQ8eOgc7JMIMm), a replacement base without a trailing `/`
(PRRT_kwDOQ8eOgc7JMIMW), and the deadlines' upper bound (PRRT_kwDOQ8eOgc7JMIMk). Then its findings on
61bc5fad87, 87 lines with their tests: each checkout's own working tree (PRRT_kwDOQ8eOgc7JNoUh), and both
checkouts probed again after the scan (PRRT_kwDOQ8eOgc7JNoUM). After the merge with main 91a379cf0d, Changes item 9
lowers the count from 1107 to 1088: `--no-replace-objects` in the host's git replaces the replacement-ref check
and its tests (PRRT_kwDOQ8eOgc7JKi1r and PRRT_kwDOQ8eOgc7JMIMW). The merges with main 95763cf77b and 0674a64f7b
change no line of this PR. Then its findings on 0f6a278c21, 80 lines with their tests: the capsule's index entries
counted in the capsule (PRRT_kwDOQ8eOgc7JlnmJ), and what the byte check compares (PRRT_kwDOQ8eOgc7Jlnmo). The
merges with main 8cf252aefa and 022dde6d3a change no line of this PR. Then its findings on bed2193cb9, 64 lines with
their tests: the failure marker on its own line (PRRT_kwDOQ8eOgc7JzkDR), and each probe's deadline cut to the run's
(PRRT_kwDOQ8eOgc7JzkCt). Copilot's review of 4984c76427 asked how a capsule probe's timeout accounts for the
executor's wait past it; two docstrings and a test name now say what Changes item 11.2 traces.

## Related Issues/PRs

1. #3351 makes a governed run's DAG tasks governed. Its review found this mismatch in a governed A → B chain.
2. A context pack built inside the capsule, so a governed run keeps its repository map, is planned next.
3. #3486 builds the pack and reads the files in scope on every round, a local run's included. It replaced the
   follow-up planned here for a local run's stale cached files.
4. #3569, merged, and brought in by the merge with main 91a379cf0d: repo-index's git scanner clears every
   repository variable, reads no replacement objects (threads PRRT_kwDOQ8eOgc7JKi0j and PRRT_kwDOQ8eOgc7JKi1r),
   and lists the tree it records (thread PRRT_kwDOQ8eOgc7JX8lC).

## Checklist

- [x] A governed implement builds a host context pack only when the host worktree and the capsule are clean at the
  same commit, and decides on every entry
- [x] Its git probes in the capsule and the host worktree run within configured deadlines, each cut to the run's
  deadline, and an interrupt propagates
- [x] Clean means no status entry and no index entry that hides a change, on either side
- [x] Which source it used is recorded, and a run with no map logs a warning from the catalog
- [x] Local mode is unchanged
- [ ] Every Copilot finding fixed or answered
