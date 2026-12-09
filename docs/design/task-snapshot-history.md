<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# Task snapshot history outside the agent's reach

Status: draft, 2026-11-08. Scope: local-mode task worktrees in `dag-executor`. Once accepted, the event and evidence
contracts go into N3 and N6, and the resume rule goes into N2-delta §8. The specs cited here are in
`specs/normative/`. This doc is design only, with no code.

Terms: *worktree* means the task's linked worktree, the directory `git worktree add` made. *Work tree* means the
files git tracks in a directory, as in `--work-tree`. In `dag-executor` opts, `:workflow-id` already means the run id
(`persist-opts` sets it from `:execution/id`), and this design keeps that name. `:workflow/id` is only the workflow
definition's id.

Reference: PAODO-Workspaces `doc/adr/accepted/platform/adr-workspace-git-versioning.md` and `lib/infra/git/`.

## Problem

In local mode each task runs in a linked worktree of the host checkout (`create-worktree` in
`protocols/impl/worktree.clj`). The worktree owns HEAD, the index and the files. The config and all other refs are
shared with the host. The implementer role has `Bash` and runs git steps (`config/agent/tool-policy.edn`). Every
record the platform keeps of a task's files can be changed by the agent, or is built from state the agent controls:

1. **Task branch.** It lives in the shared ref store, so the agent can reset, amend or delete it.
2. **Persist bundle.** `archive-bundle!` runs `git add -A` and `git commit --no-verify` inside the worktree under
   the shared config. So it follows `.gitignore` and `.gitattributes` the agent edited. Since #2527 these git calls
   run with hooks and `core.fsmonitor` off. Every phase overwrites the one file,
   `<archive-dir>/<workflow-id>/<env-id>.bundle` (`persist-opts` passes the environment id as `:task-id`).
3. **Scratch refs.** `scratch-commit!` writes `refs/miniforge/scratch/<workflow-id>` into the shared ref store. Only
   the interface exports it; no production code calls it.

Two problems found while checking this against the code on 2026-11-08. Both have since been fixed on `main`, the first
by #2477 and the second by #2476:

1. **A `--from-phase` rewind restored later work.** `apply-from-phase` (`bases/cli/.../commands/resume.clj`) picks the
   checkpoint of the last kept phase. `restore-local-workspace-checkpoint!` passed only `:bundle-path` and `:branch` to
   `restore-from-bundle!`, which fetches the bundle's branch tip. That bundle was overwritten by the latest phase, so
   the rewind started from work its docstring says it never restores. Since #2477 the restore pins the branch at the
   checkpoint's `:workspace/commit-sha`. The resumed worktree's HEAD is then read and compared with it. A missing
   commit, a mismatch or an unreadable HEAD refuses the resume.
2. **`host-git-guard` did not watch code-execution keys.** Besides remote-tracking refs, the only config keys it
   compared were remote URLs and `insteadOf` (`redirect-config-pattern`). Running `git config core.hooksPath <dir>`
   in a linked worktree writes the host's `.git/config` (tested). The host's next commit, including the operator's
   own, then runs those hooks. The guard now also compares the keys in `command-config-pattern`, so it reports
   this change. It still reports after the fact and does not prevent the write.

## Goals

1. Keep a per-task history of the full work tree, taken by the platform at fixed points. Keep it in a store that git
   commands run in the work tree cannot reach. A nested repo's contents are the one exception (Store, item 5).
2. Restore any recorded point by a verified SHA.
3. Record each SHA in the event stream when the snapshot is taken, for resume and evidence.

Out of scope: stopping host config and ref changes (decision 1), side effects outside the tree, and governed capsules
(decision 3).

## What "cannot reach" means here

In local mode the agent runs on the host as the operator's user. File tools are confined to the worktree
(`path-refusal` in `agent/tool_policy.clj`). `Bash` is not sandboxed: `:bash/deny-patterns` is a list of regexes.
So no host path is fully out of reach. The store is out of reach of:

1. git commands run in the work tree;
2. the file tools;
3. the work tree's own ignore, attribute and hook settings.

A deliberate `Bash` write into the store is detected, not prevented. The SHA in the event stream fixes the tree it
names, so a changed store no longer matches. Changing the history unnoticed means editing two platform stores on
purpose, which ordinary git use cannot do. That ordinary git use is what happened on 2026-08-06. The plan also adds
the snapshot root to `:bash/deny-patterns` (PR 4).

Governed mode does not change this yet. A command that runs inside the capsule sees its own workdir, a tmpfs unless the
plan mounts one. It sees only the host paths its plan mounts, so it cannot reach a store on the host. But the governed
agent CLI still runs on the host, in the host worktree (Executor wiring). So its `Bash` reaches the store exactly as a
local agent's does. Governed mode keeps the store out of reach by construction only once the implementer runs inside the
capsule (N11 §6.1).

## Design

### Store

1. One bare git dir per task: `<snapshot-root>/<run-id>/<store-id>.git`. `run-id` is the run's `:execution/id`, a UUID,
   the same id the run's events, bundles and checkpoints are keyed by. It is not the workflow definition's
   `:workflow/id`. The new user-config key `:workflow/snapshot-root` defaults in code to `<miniforge-home>/snapshots`,
   as `:workflow/worktree-root` does (`default-base-path`). Like that key, it stays out of `default-user-config.edn`, so
   `MINIFORGE_HOME` moves it. `store-id` is the full task id given to `acquire-environment!` when the store was created;
   the environment id holds only its first 8 characters. The store id is never derived again later.
   `environment-records/build` gives each acquisition a fresh random task id unless the definition id is a UUID. A
   derived id would put a resume in a new store. Every snapshot event records the store's dir, and a resume passes that
   dir back (Executor wiring, item 1).

   The store copies ignored files the secret scan never sees, such as `.env` or `.claude/settings.local.json`, and keeps
   them for the retention period. So `<snapshot-root>` and every dir under it are created owner-only (`0700`). The store
   refuses a snapshot root that is a symbolic link, as `checkpoint-store-lock` refuses a linked `.locks` dir. `0700`
   keeps other users out. It does not keep out the agent, which in local mode runs as the operator's user and can
   already read the operator's home. What the store adds is time: the files outlive the worktree. The deny-pattern entry
   for the snapshot root (PR 4) catches commands that name it, which, as for writes, detects rather than prevents.
2. `git --git-dir <dir> init --bare`, so the store has `core.bare=true` and no `core.worktree`. Every command that
   reads or writes files names the work tree with `--work-tree`, which overrides `core.bare` (tested). Before the
   first add, write `info/attributes` containing `* -text -filter -ident !eol !working-tree-encoding`.
   `info/attributes` outranks in-tree `.gitattributes`. Without it, a work tree with `text=auto eol=crlf` was stored
   with LF line endings instead of the CRLF on disk (tested).
3. Every command is `git --git-dir <dir>`, plus `--work-tree <worktree>` when it touches files, with
   `-c core.excludesFile=/dev/null -c core.hooksPath=/dev/null -c core.fsmonitor=false -c commit.gpgsign=false` and a
   fixed `user.name`/`user.email`. The process starts from an empty environment holding only `PATH`, `LC_ALL=C`,
   `GIT_CONFIG_GLOBAL=/dev/null`, `GIT_CONFIG_NOSYSTEM=1` and `GIT_COMMON_DIR=<dir>`, plus the per-write
   `GIT_INDEX_FILE` the store itself sets (Executor wiring). An explicit `--git-dir` still honours a `commondir` file in
   that dir. A store with one pointing elsewhere read the other repo's config (tested). Setting `GIT_COMMON_DIR` to the
   store overrides the file (tested). An explicit `--git-dir` overrides `GIT_DIR` but not an inherited `GIT_INDEX_FILE`
   or `GIT_OBJECT_DIRECTORY`; a stray `GIT_INDEX_FILE` moved the index (tested). With an explicit `--git-dir` git does
   no discovery, so it never opens the worktree's `.git` file or the host's `.git/config`.
4. A snapshot is `add --all --force` and then a commit only if the tree changed. The first commit uses
   `--allow-empty`, so every store has a root commit. Tested: ignored files are kept, and the worktree's own `.git`
   file is skipped. An uninitialized submodule directory is empty, so it is not recorded. So the baseline is read
   from disk and never assumed equal to `base-sha`'s tree. On this repo the two differ by the empty
   `standards/miniforge` and an ignored `.claude/settings.local.json`.
5. A nested repo, such as an initialized submodule, is stored as a gitlink: its HEAD commit only. Its files and
   uncommitted changes are not in the snapshot, and a restore into an empty directory leaves it an empty directory
   (tested). The first version keeps this limit and reports it. Each snapshot result lists the gitlink paths as
   `:nested-repos`, so evidence shows which paths a snapshot does not cover. The goals exclude those paths. Capturing
   them would need a store per nested repo, which waits until a task needs it. The store passes
   `-c advice.addEmbeddedRepo=false`, so this case adds no hint text to its output.
6. No alternates. Borrowing the host's objects made the first snapshot 13x faster. But then `git gc` run in the
   agent's worktree could delete objects the snapshots depend on.

### When snapshots are taken

| Point | Hook | Tag |
|-------|------|-----|
| baseline | `acquire-environment!`, after the worktree exists | `baseline/<n>` |
| phase | each phase boundary, before the persist (`runner_phase_step.clj`) | `phase/<n>-<phase>` |
| final | `runner-session/execute!`, before output extraction | `final/<n>` |
| release fallback | `release-environment!`, only when `execute!` took no final snapshot | `final/<n>` |

`n` is one counter over all the store's tags: one more than the highest `n` already there, read under the store
lock. So the order survives a restart, a resume that reuses the store, and tags a new attempt imported, and "follows"
below means a higher `n`. A snapshot with no change makes no commit, but it still tags the current commit and is
still reported. So "state after phase X" always resolves.

The phase snapshot does not go through `persist-workspace!`. `persist-workspace-at-phase-boundary!` sometimes returns
without calling the executor. It skips the executor when a gate denied the phase for secrets or the outgoing scan finds
a secret. It also skips it with no executor, environment id or worktree. A snapshot taken inside the persist would be
lost in exactly those cases. So the boundary first calls `snapshot-at-phase-boundary!` (new, `runner_environment.clj`),
which never calls the persist, and then the persist as today. A found secret does not stop the snapshot. The store is
never pushed or exported, because it already holds ignored files the scan never sees (decision 2). With no executor,
environment id or worktree there is nothing to snapshot, and in local mode the boundary reports
`:workspace/snapshot-failed` with that reason.

The final snapshot is taken in `execute!` because release comes too late for evidence. `execute!` extracts the output,
including its evidence fields, and finalizes it. Only then does `runner-lifetime/protect!` run the release cleanup.
Release still takes a final snapshot when no `final/` tag follows the latest `baseline/` tag, which happens when
`execute!` threw before output extraction. That snapshot is in the event stream only; that run has no output to carry
evidence. A killed process gets neither, and its last phase snapshot stands. On a resume, every acquire takes a new
baseline after any reopened or imported tags. So an earlier attempt's `final/` tag never counts as this attempt's.

### Executor wiring

A wrapper record `SnapshottedExecutor` (new, `protocols/impl/snapshotted.clj`), shaped like `HostGuardedExecutor`.
It reports its delegate's `executor-type`, because selection code branches on `:worktree`. It is composed outermost
in `create-executor-registry` (`executor.clj`):
`(snapshotted (guard-host-git (create-worktree-executor ...)))`. Outermost, because on drift the guard returns its
error in place of the release result, which would drop snapshot data reported from inside it.

1. `acquire-environment!`: delegate, then take the baseline. The store's run id comes from env-config `:workflow-id`,
   which no caller passes today. `runner-preparation/acquire-environment` passes the definition's
   `(:workflow/id workflow)` to `acquire-execution-environment!`, while the run id sits in its opts as `:workflow-id`
   (`run-pipeline` sets it to the run's id). PR 4 passes that run id to `acquire-execution-environment!` as a separate
   argument and puts it in env-config. The definition id keeps its current uses. The worktree executor's scratch
   registry also reads env-config `:workflow-id`, but only to record an in-memory entry. `task-executor/runner.clj` also
   acquires environments, but nothing in production calls it, so it is left as is. With no run id there is no store, and
   the snapshot reports `:no-workflow-id`. On a resume in place, env-config carries `:snapshot-dir`, the store dir the
   run's last snapshot event names. The wrapper reopens that store rather than creating one under the new task id. On a
   new attempt, env-config carries `:snapshot-import` instead: the source run's store and the tags the attempt inherits.
   The wrapper fetches those tags into its new store right after `init`, before the baseline. Either way the tag counter
   continues after the tags already there.
2. `snapshot-workspace!` (new, in the `dag-executor` interface): take a snapshot of a given kind and phase. On an
   executor that is not wrapped it returns nil. It never calls the delegate. `persist-workspace!` passes through
   unchanged.
3. `release-environment!`: take the release-fallback snapshot when one is due, delegate, then `git repack -adq`.
4. `restore-workspace!` with `:snapshot-dir`, `:snapshot-sha` and `:tree-sha`: verify
   `rev-parse --verify <sha>^{commit}` and that the commit's tree equals `:tree-sha`. Every command runs with
   `GIT_NO_REPLACE_OBJECTS=1`, so a `refs/replace/` entry cannot swap in another object behind a matching name. Before
   touching the worktree, check every object the commit reaches with `fsck --strict --no-dangling <sha>`. It re-hashes
   them and fails on a missing or corrupt one (tested: exit 2 for a missing blob, 3 for a corrupted one). A failed check
   leaves the worktree unchanged and reports `:snapshot-unusable`, and resume falls back to the bundle. Then, under a
   temporary index, `add --all --force` and `read-tree -u --reset <sha>`. The add puts the target's current files in the
   index, so the read-tree also deletes files the snapshot lacks. A restore never moves a ref: `reset --hard` would
   rewind the history branch and skip its compare-and-swap. Tested: the tree matched the snapshot exactly, an extra file
   was deleted, a removed one came back, and the history branch did not move. A nested repo is the exception (Store,
   item 5). Restore runs under `umask 077`. Git records only the executable bit, so a restored file otherwise takes the
   process umask. A `0600` `.env` came back `0644` under `umask 022` and `0600` under `umask 077` (tested). Owners, ACLs
   and extended attributes are not captured at all. Other opts go to the delegate unchanged.

The store also checks the files git reads from it besides objects and refs. The check runs before every store operation
except init: snapshot, restore, import and repack. The store's `config` and `info/attributes` must match what `init!`
wrote. `commondir`, `objects/info/alternates` and `refs/replace/` must not exist. `GIT_COMMON_DIR` already overrides a
`commondir` file, so the check reports the edit rather than leaving it in place unnoticed. A difference reports
`:store-tampered`, and the store is not used for that operation or later ones. Checking before each snapshot matters.
Suppose `info/attributes` were removed mid-run. The worktree's attributes would then normalize the bytes the next
snapshot stores, and that snapshot's recorded SHA would vouch for the changed bytes. Like the SHA check, this detects a
deliberate edit; it does not prevent one.

A snapshot result is `{:kind :phase :sha :tree :tag :dir :changed? :bytes :nested-repos}`, or
`{:kind :error :reason ...}` on failure. `:nested-repos` is the vector of gitlink paths, empty when there are none.
`snapshot-workspace!` returns the result; acquire and release results carry it as `:workspace/snapshot`. The runner
collects each one in the context's `:execution/workspace-snapshots`: the baseline, one per phase boundary, and the
final one in `execute!`. The baseline needs explicit carrying. `describe` (`environment_records.clj`) builds the
acquired environment map from five fixed keys and drops the rest, so PR 4 adds `:workspace/snapshot` to that map.
`runner_preparation.clj` then copies it into `:execution/workspace-snapshots`, beside
`:execution/environment-metadata`, and the acquire event is published from the same map.

Within a process, writes to one store are serialized by a JVM lock keyed on its git dir. Across processes, two file
locks apply, both through the port's `:lock!` and `:unlock!`. The run owner lock alone is not enough, because its file
lives under the checkpoint root. Two processes with different checkpoint roots can both own the same run id and reach
one store.

1. **Slot lock.** One of 256 fixed slot files under `<snapshot-root>/.locks/`, picked by the run id's hash, as
   `checkpoint-store-lock` does under the checkpoint root. Slot files are never deleted, so a lock is always on the
   file its path names. It is held briefly and waited for, with a timeout.
2. **Store lock.** `<store-id>.lock` beside the store, held from acquire to release with a non-blocking `tryLock`.
   A process opens this file only while it holds the run's slot lock.

Each lock file has at most one open channel per process. Closing any descriptor of a file releases the process's
locks on it, so a second channel would silently drop the first one's lock. Both locks therefore sit behind an
in-process registry keyed on the file, as `checkpoint-store-lock` keeps its slots behind a `ReentrantLock`. A second
slot taker in the same process waits on the in-process lock. A second acquire of a store this process already holds
reports `:store-busy` without opening the file.

Acquire takes the slot lock, creates or opens the store, takes the store lock, and then releases the slot lock. A
process that cannot take the store lock leaves the store alone, and its snapshots report `:workspace/snapshot-failed`
with `:store-busy`; it does not wait.

The OS drops a lock when its holder dies, but a git child of a killed process can keep running. So the store lock
alone does not prove that nothing else writes, and the store never deletes a lock file git made. Instead, no two
writes share state that a survivor could corrupt:

1. Each `snapshot!` and `restore!` sets `GIT_INDEX_FILE` to a new file under `<store>/tmp/` and deletes it when
   done. The platform environment controls that variable (Store, item 3). No shared index means no `index.lock`
   to leave behind.
2. Refs move by compare-and-swap. `update-ref refs/tags/<tag> <sha> <zero-oid>` creates a tag only if it does not
   exist, and the history branch moves only from the commit the snapshot started from. A surviving child and a new
   holder cannot both succeed: one fails the swap and reports `:workspace/snapshot-failed`.
3. Acquire deletes `tmp/` files older than a day.

GC deletes a run's stores only while holding that run's slot lock. For each store it first checks the in-process
registry and skips a store this process holds. It never opens that store's lock file, because closing any descriptor of
a file releases the process's locks on it. Otherwise it tries the store lock. If the lock is held it skips the store; if
not, it deletes the store and its lock file, then releases. It removes the run dir once it is empty, still under the
slot lock. Nothing else can hold an open descriptor to a file GC unlinks, since every opener holds the same slot lock
first.

The wrapper calls the store through a `SnapshotStore` port, a map of `:init!`, `:lock!`, `:unlock!`, `:snapshot!`,
`:verify!`, `:restore!`, `:import!` and `:repack!` given at composition. The wrapper defines the port; the
git-backed store implements it (PR 3), and `create-executor-registry` passes that store in. The wrapper's tests pass
fakes.

**A snapshot failure never fails the acquire, phase or release it belongs to, but it is never silent.** It reports
`:workspace/snapshot-failed`, and the gap shows in evidence. This follows the rule N11 §7.3 (No Silent Downgrade,
`N11-task-capsule-isolation.md`) sets for a downgrade: a failure is logged and recorded in evidence.

Governed mode also acquires a host worktree (`governed-environment/acquire!`), and today the agent works in it. The
governed record's `:worktree-path` is that host worktree, the implementer resolves its working dir from it
(`resolve-execution-workdir`), and the host LLM subprocess runs there. `runner_preparation.clj` sets
`:execution/exec-fn` to the capsule, but no production code reads it. So governed runs keep snapshots of the host
worktree, the same as local runs. Keeping the wrapper on is not enough by itself. `attach-capsule` builds the governed
record from the capsule and keeps only the host worktree's path and executor pair, so the host baseline result is
dropped. The context then holds only the capsule pair, and `snapshot-workspace!` on that unwrapped pair returns nil. So
PR 4 makes `attach-capsule` keep the host record's `:workspace/snapshot`. The context gains
`:execution/snapshot-executor` and `:execution/snapshot-environment-id`: the host worktree pair in governed mode, the
main pair in local mode. Phase, final and restore calls use that pair. Release already reaches the host pair through
`release-acquired-environments!`, so the release fallback needs no change. Governed host-worktree snapshots are turned
off (`{:worktree {:snapshots? false}}`) only in the same change that routes the implementer into the capsule (N11 §6.1),
not before.

## Decisions

### 1. Beside linked worktrees, not a switch to clones

The store and clones fix different things. The store protects the platform's record of the files. Clones stop the
shared config and refs. An agent in a clone can still rewrite its own history, so the store is needed either way.
It also works unchanged on a clone's work tree. Clones are the real fix for the problem `host-git-guard` reports,
but they change the task flow:

1. `branch-registry` cuts child worktrees from parent task branches in the shared ref store.
2. Release pushes from the worktree.
3. Resume fetches a bundle into host refs before `worktree add`.

Each of these would need an explicit fetch or push between the clone and the host. `--local` copies objects when
the worktree root and the checkout sit on different volumes. That is the default here: `~/.miniforge/worktrees`
versus `/Volumes/Work`, with 105 MB of objects. Clones need their own design (follow-up 4).

### 2. Feeding events, resume and evidence

1. **Events (N3).** A new `:workspace/snapshotted` event with `env-id`, `phase`, `snapshot-kind`
   (`:baseline`/`:phase`/`:final`), `snapshot-sha`, `tree-sha`, `snapshot-tag`, `snapshot-dir`, `changed?`,
   `bytes` and `nested-repos`, plus `:workspace/snapshot-failed`. Both are added beside `:workspace/persisted` in
   `event_stream/schema.clj`, with constructors in `event_stream/core.clj` and `interface/events.clj`. They are
   published from the snapshot results:
   1. acquire, in `runner_environment.clj`;
   2. every phase boundary, whatever the persist did, in `snapshot-at-phase-boundary!` (`runner_environment.clj`);
   3. final, in `runner_session.clj`;
   4. the release fallback, in `boundary/environment.clj` and `runner_cleanup.clj`.
2. **Resume (N2-delta §8).** `extract-workspace-snapshots` goes in `workflow_resume/core.clj`, beside
   `extract-workspace-checkpoints`. `apply-from-phase` picks the snapshot of the last kept phase, by the same rule as
   the checkpoint. The worktree is first placed at that phase's `:workspace/commit-sha`, which #2477 already does. After
   acquire, `restore-workspace!` resets its files to the snapshot. This is a second step: the bundle restore has to
   happen before the worktree exists, and the snapshot restore needs it to exist. With no usable snapshot (pruned, or a
   bad SHA), resume falls back to the bundle and warns.

   A resume in place keeps the run id and passes the recorded store dir (`:snapshot-dir`), so it reopens the same store.
   A new attempt has its own run id and store. It imports the snapshots it inherits at acquire (`:snapshot-import`).
   That is a `fetch` of their tags from the source run's store into its own, under the same platform flags and
   environment. The source belongs to another run, so the import holds the source store's lock through the fetch. It
   takes it as acquire does: the source run's slot lock, then the store lock, then it releases the slot lock. The
   in-process registry rules apply. GC then skips the source while the fetch runs. If the source lock is busy, or the
   fetch fails, nothing is carried forward and the attempt falls back to the bundle. That fallback is reported, not
   silent: `:workspace/snapshot-failed` with `:import-failed` and the source dir. Evidence then shows the attempt has no
   inherited snapshots, and a later rewind to an inherited phase uses the bundle. Only after the fetch succeeds does it
   carry their events forward, naming its own store. Each event's other fields, `nested-repos` included, stay unchanged,
   as `resume.clj` already carries persisted checkpoints. So every store holds every snapshot its run's events and
   evidence name, and GC can judge each run's store on that run alone (decision 4). When the source store is already
   gone, the attempt falls back to the bundle and warns.
3. **Evidence (N6).** An optional `:evidence/workspace-snapshots` field holds
   `[{:kind :phase :sha :tree :tag :nested-repos}]`. `:nested-repos` lists paths only, so evidence shows which paths
   a snapshot does not cover without holding any of their content.
   `extract-output` (`runner_outcome.clj`) builds it from `:execution/workspace-snapshots`, next to
   `:evidence/execution-mode`. It is declared in `evidence_bundle/schema.clj` and projected in `projection.clj`.
   `extract-output` runs inside `execute!`, before release, which is why the final snapshot is taken there. Evidence
   carries the SHAs only, never the content. The store holds ignored files that the persist secret scan never sees
   (the measurement above captured `.claude/settings.local.json`), so the store is never pushed or exported. A
   verifier checks each SHA against the store and runs `git fsck`. Evidence can outlive its store, which retention
   deletes (decision 4). The verifier then reports `:store-pruned`, which is distinct from a mismatch: the SHAs still
   name the trees, but nothing local can show their content. A run whose evidence must stay checkable is pinned, and
   a pinned run's store is never collected.

### 3. Governed capsules: not now

1. No shared common dir. The capsule clones into its own `/workspace`, a tmpfs unless the plan mounts one
   (`bootstrap-workspace!`, `build-runtime-fs-args`). The registry applies `host-git-guard` only to the worktree
   executor.
2. Anchors already exist by SHA. Bootstrap records `:base-sha`. `git-persist!` pushes a commit whose SHA is recorded. A
   platform-managed HTTP credential joins platform-issued network commands only (`workspace-exec-fn`), so the capsule
   never holds that one. That guarantee does not cover SSH. When no HTTP credential resolves, network commands go to the
   recorded `:clone-url`. An SSH clone then authenticates with the key in the capsule's image (`capsule_git.clj`).
3. What a capsule lacks compared with local mode: ignored files, and the state of a capsule that dies before persist.
   Capturing either means streaming the tree out through `exec`. `copy-from-container` already runs under the bounded
   capture (`run-runtime-process-timed`). Its default ceiling is 64 MiB per stream (`capture.edn`), and it fails on
   overflow. So a large tree fails rather than exhausting memory. What a tree larger than that ceiling needs is a
   transfer that streams to disk, not into `:out-bytes`. If that is wanted later, the same store and events apply, fed
   by `tar -c` streamed into a host staging dir.
4. This decision covers the capsule only. Until the implementer runs inside the capsule (N11 §6.1), a governed run's
   agent edits the host worktree. That worktree gets snapshots as in local mode (Executor wiring).

### 4. Pruning and disk growth

Measured on this checkout (5,589 files, 47 MB): the first snapshot took 5.4 s and wrote 37 MB of loose objects. A
repeat with no change took 0.15 s, and `repack -ad` packed the store to 15 MB in 3.5 s. Later snapshots add only
changed blobs.

1. Repack at release, so a finished task costs about one packed tree plus its changes.
2. Retention follows checkpoints (N2-delta §7): keep at least 30 days, never collect a pinned run, run at most once a
   day. Whole `<run-id>/` dirs are deleted by the `gc-checkpoints!` pass, under its existing safety rules: a root
   outside `MINIFORGE_HOME` is refused and live runs are kept. Deletion follows the lock rule in Executor wiring: the
   run's slot lock, then each store's lock. `.locks/` itself is never deleted. `disposition` judges a run by its own
   age, pin state and live events only. That is safe here because a new attempt imports what it inherits into its own
   store (decision 2). So no run's store holds objects another run still names. Tests set `MINIFORGE_HOME` or pass an
   explicit snapshot root, never the real home.
3. No size ceiling in the first version. Each event carries `bytes` (`count-objects -v`), so growth shows. Open
   risk: the store sits on the same volume as the worktrees, and an agent that writes gigabytes into the tree
   doubles them.

## Implementation plan

Each PR stays under the 600-line budget and merges bottom-up. Domain holds only pure functions. Every git process
runs in the infrastructure store, which implements the application's `SnapshotStore` port.

| PR | Stratum | Contents | Depends on |
|----|---------|----------|------------|
| 1 | domain | `dag_executor/snapshot_policy.clj`, pure: store path, tag names and the next `n`, the git argv and environment for each operation, result shapes; pure tests | — |
| 2 | application | `snapshotted.clj` wrapper and the `SnapshotStore` port it calls; `snapshot-workspace!` in the interface; tests with a fake store | 1 |
| 3 | infrastructure | `dag_executor/snapshot_store.clj`, implementing the port: the slot and store locks; runs PR 1's commands for init, snapshot, verify, restore, import and repack; tests on scratch repos for the cases above | 1, 2 |
| 4 | wiring | composition in `executor.clj` with PR 3's store, governed runs included until N11 §6.1 lands; `:workflow/snapshot-root` resolution; run id through acquisition; `:workspace/snapshot` kept by `describe` and `attach-capsule`; `:execution/snapshot-executor` pair; phase-boundary and final calls; `:execution/workspace-snapshots`; deny-pattern | 3 |
| 5 | adapter | N3 amendment; event schema and constructors; publication at acquire, phase, final and release | 4 |
| 6 | application | N2-delta §8 amendment; resume and rewind restore from snapshots; `:snapshot-dir` for a resume in place and `:snapshot-import` for a new attempt, holding the source store's lock | 5 (follow-up 1 done in #2477) |
| 7 | adapter | N6 amendment; `:evidence/workspace-snapshots` in `extract-output`; verifier | 4 |
| 8 | infrastructure | snapshot dirs in the checkpoint GC pass, deleting under the slot and store locks | 4 |

## Follow-ups outside this design

1. Done in #2477: a rewind pins the task branch at the kept checkpoint's `:workspace/commit-sha`. It refuses the
   resume when the worktree's HEAD does not match.
2. Done in #2476: `host-git-guard` also watches config keys that run commands or pull in other config. Examples
   are `core.hooksPath`, `core.fsmonitor`, `core.sshCommand`, `include.path`, `includeIf.*`, `credential.helper`,
   `filter.*` and `diff.*.textconv`.
3. Done in #2527: `archive-bundle!`'s git calls run with hooks and `core.fsmonitor` off, as the store's do.
4. A design for task clones in place of linked worktrees. This is the prevention that `host-git-guard`'s docstring
   names.
5. Retire `scratch-commit!` and `notify-file-written!` once PR 6 lands: the store does what they were meant to, out
   of the agent's reach.
