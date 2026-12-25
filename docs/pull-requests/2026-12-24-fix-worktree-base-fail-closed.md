<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix/worktree-base-fail-closed

## Overview

`provision/create-empty-worktree` made a task worktree at the host's
HEAD, not at its base, whenever it could not create the task branch, and
returned ok. This PR makes a local run fail closed instead, with a typed
error naming the base. A governed run's placeholder worktree may still
fall back, and its result now says so.

1. The base is resolved as given, only as a commit
   (`git rev-parse --verify --quiet --end-of-options <base>^{commit}`),
   else as
   origin's remote-tracking ref (`refs/remotes/origin/<base>`), and the
   result records which as `:base-source` (`:local` or
   `:remote-tracking`). A branch never checked out on the host, such as
   a feature branch only on origin, is used at origin's sha, and no
   local branch of its name is made. Only `origin` is read.
2. `git worktree add -b <task>` is given only the resolved sha, never a
   branch name.
3. In local mode, a base that resolves neither way fails with
   `:worktree-base-missing` and no `git worktree add` runs. When the
   repository has remotes and none is `origin`, the error names them. A
   task branch that cannot be created fails with
   `:worktree-branch-locked`, naming the ref's lock file, which is left
   for the operator to remove, or `:worktree-create-failed`, naming the
   task branch, the base and git's error.
4. In governed mode, the placeholder worktree, whose content the capsule
   does not use, still falls back to `git worktree add --detach`. Its ok
   result has `:base-sha nil` and a `:fallback` record
   (`{:kind :detached-head :base-ref <base> :reason <why>}`), which the
   worktree executor puts in the environment's metadata.
5. The worktree executor passes `:detached-fallback? true` only when the
   env-config's `:execution-mode` is `:governed`.

This changes behaviour: a local run that used to start, without a word,
on the host's HEAD instead of its base now fails with a typed error. A
local run whose base exists only on origin, which used to run on a new
local branch of the base's name, now runs on its task branch at origin's
sha.

## Motivation

The trace of the fallback on main found two shapes, both returning ok:

1. The base does not resolve, so `:base-sha` is nil and the worktree is
   at the host's HEAD. In local mode this happens when no branch is
   named and the repository has no "main" (`runner-preparation` defaults
   to it), when a named branch exists nowhere, and when a DAG child's
   base, a parent's local branch, is gone.
2. The base resolves but the task branch cannot be created, as with a
   ref lock left by a killed git. The result claims `:base-sha <base>`
   while the worktree is at the host's HEAD, so every `base-sha..HEAD`
   consumer reads the wrong range: release, the git-change gate, the
   implement context and the persist bundle.

A third shape comes from git itself. When `rev-parse` cannot resolve the
base, main passes the base's name to `-b`. Tested with git 2.54.0
(Apple Git-157), with `GIT_CONFIG_GLOBAL=/dev/null` and
`GIT_CONFIG_NOSYSTEM=1`, in a clone that has `develop` and `feature/x`
only on origin:

1. `git -C <repo> rev-parse develop` and `git -C <repo> rev-parse
   feature/x`, the call `create-empty-worktree` makes, both exit 128.
   Neither resolves to `origin/<name>`. A name with a slash behaves the
   same as one without.
2. `git worktree add -b task <path> develop` and the same with
   `feature/x` both exit 0. Each makes a local branch of the base's name,
   tracking origin, and checks it out. `task` is never created.

So on main a task whose base is only on origin runs on a new local
branch named after its base, and its commits land there.

The workflow PR (`fix/run-default-branch`) resolves the default branch
when a run names none, so failing closed does not break a repository
whose default branch is not "main". It also reports a recorded
`:fallback` as a `:workspace/fallback` event, which the event-stream PR
(`feat/workspace-fallback-event`) adds, and passes `:execution-mode` in
the env-config. Its doc lists the places where "main" is still a
default.

## Changes in Detail

1. `worktree/base.clj` (new): `resolve-base` returns the base's sha and
   `:base-source`, or a nil sha and, when no remote is `origin`, the
   remotes. Each git call ends by the run's deadline. `missing-text` is
   the catalog text for a missing base.
2. `worktree/provision.clj`:
   1. `add-attempts` makes the two `-b` attempts only with a sha, and the
      detached attempt only with `:detached-fallback?`.
   2. `made` builds the ok result: `:base-sha`, `:base-source` and
      `:base-ref`, or for a detached worktree `:base-sha nil` and
      `:fallback`.
   3. `branch-failure` builds the three errors above. It looks for the
      lock under `git rev-parse --git-common-dir`, so a linked worktree's
      repository is handled.
   4. `create-empty-worktree` and `create-worktree` take an options map,
      `{:deadline-ms :detached-fallback?}`.
3. `worktree/deadline.clj`: `add-git` is renamed `git-by`, since it now
   runs the base's lookups too.
4. `worktree/executor.clj`: passes `:detached-fallback?` from
   `:execution-mode`, and records `:base-source` and `:fallback` in the
   environment's metadata.
5. `config/dag-executor/runtime/messages/en-US.edn`:
   `:worktree/base-missing`, `:worktree/base-missing-no-origin`,
   `:worktree/branch-locked` and `:worktree/branch-create-failed`.

### The base lookup reads the name only as a commit

A security review found that `worktree/resolve-branch-sha` ran
`git rev-parse <branch>` without `--verify`. Plain rev-parse passes an
argument that is a path in the working tree through, exiting 0, and
reads a name such as `--show-toplevel` as an option. A base named
`docs`, a directory in the repository and a branch only on origin, so
resolved locally to the text `docs`, with `:base-source :local`, and
the origin lookup and the fail-closed error never ran. Checked with git
2.54: `git rev-parse docs` prints `docs` and exits 0, and
`git rev-parse --show-toplevel` prints the repository's path.

1. `resolve-branch-sha` runs
   `rev-parse --verify --quiet --end-of-options <branch>^{commit}`, as
   governance-provenance's `resolve-revision` does, and returns the
   output only when it is a full object id (new `worktree/object-id?`,
   SHA-1 or SHA-256), else nil. The origin lookup in `resolve-base`
   applies the same check.
2. Its one caller is `base/resolve-base`, which `create-empty-worktree`
   calls for every task worktree (through `create-worktree` and the
   worktree executor's `acquire-environment!`).
3. Behaviour changes: a path or an option-like name no longer resolves
   locally, so it is looked up on origin and refused when it is not
   there. An annotated tag now resolves to its commit, not the tag
   object. `git worktree add` already peeled the tag, so the worktree
   starts at the same commit (checked with git 2.54), but the recorded
   `:base-sha` is now the commit, as the executor's metadata contract
   (`:base-sha`, "Base commit SHA") says. A tree or blob id no longer
   resolves, and fails as a missing base instead of a failed add.
4. Git floor: `--end-of-options` needs git 2.24. No minimum is enforced
   anywhere: `mf doctor` checks only that `git --version` runs. Host git
   already needs 2.31 for the `GIT_CONFIG_COUNT` variables that
   release-executor's push auth sets, and governance-provenance already
   passes `--end-of-options`.

`worktree/archive.clj` runs its own `rev-parse <branch>` for the archive
check. It is not a caller of `resolve-branch-sha`, and this PR leaves it.

PR #3352's head a830d754f is merged in. Its `interrupted?` step sits in
the attempt loop between a made worktree and a retry: an interrupted
add is removed and thrown, and any other failed add is retried, so the
last one still reaches `branch-failure`. A lock failure is neither exit
130 nor an interrupt, so the refusal still names the lock file. Its
interrupted-add test gives the stubbed git a base sha
(`git-mock/with-base`) and passes the options map.

PR #3352's next head, d6df8fc76, is merged in too. It ends provisioning
with `:exec-interrupted` when the base lookup is interrupted, and that
check runs before `branch-failure`, so an interrupted lookup is not
reported as a missing base. `resolve-base` now also skips the origin
lookup and the remote listing once the local lookup has left the thread
interrupted, and the remote listing once origin's has. Otherwise each would start a git and kill it at once. The
interrupt test expects the `--verify` base lookup as the only call.

### A failed attempt leaves nothing behind

A failed `git worktree add -b` can leave the task branch: git makes it
before the checkout and keeps it when the checkout fails. When the
repository's post-checkout hook fails after the checkout, it leaves the
whole worktree: the branch, the directory and the worktree entry.
Before, only the first attempt's leftovers were removed, so the second
attempt's stayed. A local run returned its error with them in place,
and a governed placeholder's detached add failed on the directory left
at its path. Now `remove-attempt!` runs after every failed attempt,
before the next one starts or the error returns. A task-branch ref's
lock still stays, for `branch-failure` to name. Since a failed attempt
is removed when it fails, the deadline check at the top of the loop no
longer removes anything itself.

### An interrupt at the lookup of the ref's lock

After both `-b` attempts fail, `branch-failure` looks up the common git
directory to find the task branch's ref lock. An interrupt during that
lookup used to come back as a branch error, `:worktree-create-failed`,
or a locked ref reported without its lock. Now an interrupt before or
during it is `:exec-interrupted`, with the catalog text
`:worktree/create-interrupted` and the thread's flag kept, and no lookup
starts once the flag is set.

## Testing Plan

Run with a temporary `MINIFORGE_HOME`:

1. `worktree-test` (component, git stubbed):
   1. A base that resolves nowhere: `:worktree-base-missing` with the
      catalog text, and no `git worktree add` runs.
   2. A locked task-branch ref: `:worktree-branch-locked` names the
      lock, which stays.
   3. Any other failure: `:worktree-create-failed` with git's error.
   4. A governed placeholder: after two failed `-b` attempts, the
      detached add, with git's error as the reason; with a base that
      does not resolve, only the detached add, no `-b`, with the missing
      base as the reason.
   5. The base as given, then origin's remote-tracking ref, each passed
      to `-b` as a sha and recorded in `:base-source`; with remotes but
      no origin, no other remote is read and the error names them.
   6. The executor passes `:detached-fallback?` only for a governed run.
   7. The deadline tests from PR #3352 still pass.
   8. A lookup that exits 0 with no output, a path or an abbreviated sha
      resolves nothing. A local lookup that prints a path falls to
      origin's sha, and runs the `--verify ... ^{commit}` command; an
      origin lookup that prints no object id refuses the base.
   9. An interrupted origin lookup: `:exec-interrupted` with the flag
      kept, and no remote listing runs. After both `-b` attempts fail,
      an interrupted lookup of the ref's lock: `:exec-interrupted` with
      the catalog text and the flag kept; with the flag set while the
      second attempt is removed, no lookup of the lock starts.
2. `worktree-base-fail-closed-test` (new, under `projects/miniforge/test`,
   because it runs real git and takes over 100 ms):
   1. A local run with a missing base fails and makes no worktree and
      no task branch; one with a locked task ref names the lock, which
      stays.
   2. A governed placeholder at a missing base is at the host's HEAD,
      detached, with `:base-sha nil` and its `:fallback`.
   3. A base only origin has, in local and governed mode: the task
      branch at origin's sha, `:base-source :remote-tracking`, no
      `:fallback`, and no local branch of the base's name.
   4. A clone whose only remote is `upstream`: `:worktree-base-missing`
      naming it, no worktree, and no branch made.
   5. A base named `docs`, a directory in the repository and a branch
      only on origin: the task branch at origin's sha, recorded as
      `:remote-tracking`. A base named `--show-toplevel`:
      `:worktree-base-missing`, and no worktree.
   6. A post-checkout hook that fails: `:worktree-create-failed`, and
      no task branch, directory or worktree entry is left. A base whose
      checkout fails, a commit with a 300-byte file name: no task
      branch is left. A governed placeholder whose hook fails only on a
      branch checkout: the detached fallback is made at the task's
      path, and no task branch is left. Item 1's locked-ref test checks
      that the lock stays.
3. Mutants, each must be caught:
   1. `add-attempts` passing the base's name to `-b` when it does not
      resolve, as main does.
   2. `add-attempts` always adding the detached attempt, the silent
      fallback.
   3. `resolve-base` without the remote-tracking lookup.
   4. `made` keeping the base's sha for a detached worktree.
   5. The executor passing `:detached-fallback? true` for every run.
   6. `interrupted?` true for every failed add: the lock test and the
      other failed-add tests must fail.
   7. `interrupted?` always false: PR #3352's interrupted-add test must
      fail.
   8. Source mutants of `resolve-branch-sha`: the code before the fix
      (plain `rev-parse <branch>`, any non-blank output); the object id
      check removed; `--verify` removed.
   9. Source mutant: the loop removing only the first failed attempt's
      leftovers, as before. The three cases of item 2.6 must fail.
   10. Source mutants: `resolve-base` listing the remotes after an
       interrupted origin lookup; `branch-failure` without its interrupt
       check; `branch-failure` looking up the lock with the flag set.
4. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.

The tests this PR adds, or whose assertions or `testing` text it
changes, follow the testing standard: `test-<behavior>` names and
"given … → …" strings. About 15 tests in `worktree-test` change only by
wrapping their git mock in `git-mock/with-base`, which answers the new
base lookup; they keep their names. So do the tests whose only change
for the `--verify` lookup is the stubbed command they match
(`git-mock/base-lookup`) or a full sha in place of an abbreviated one.

Results, after the merge of PR #3352's head:

1. `worktree-test`, `worktree-lifecycle-test`,
   `worktree-detached-persist-test`, `executor-test` and
   `worktree-base-fail-closed-test` ran 99 tests with 344 assertions,
   0 failures and 0 errors.
2. Var mutants 2, 3, 4, 6 and 7, over `worktree-test`,
   `worktree-lifecycle-test` and `worktree-base-fail-closed-test`
   (72 tests): 17 failures and 5 errors; 8 failures and 2 errors;
   1 failure; 6 errors; 4 failures. `missing-text` without the remotes
   failed 2.
3. Source mutants 1 and 5 ran before the merge, which does not change
   the code they alter, over 51 tests: 12 failures and 1 error; 25
   failures and 3 errors.
4. The new component tests in `worktree-test` take 2 ms or less. The
   four project tests take 605 ms to 1545 ms; each makes repositories
   and runs git.
5. clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files`: clean.
6. After the test renames, `worktree-test` and
   `worktree-base-fail-closed-test` ran 52 tests and 192 assertions,
   0 failures and 0 errors.
7. After the `--verify` lookup: the ten dag-executor namespaces that
   reach provisioning (`exec-argv-test`, `interface-test`,
   `host-guarded-test`, `worktree-detached-persist-test`,
   `worktree-lifecycle-test`, `worktree-test`, `session-mount-test`,
   `executor-test`, `worktree-base-fail-closed-test` and
   `worktree-locked-entry-test`) ran 151 tests and 601 assertions, with
   0 failures and 0 errors. The three source mutants of item 3.8, over
   `worktree-test` and `worktree-base-fail-closed-test` (54 tests), were
   caught: the code before the fix, 22 failures and 1 error, among them
   both cases of the new real-git test; the object id check removed, 4
   failures in the two new component tests; `--verify` removed, 17
   failures and 1 error. Without `--verify`, rev-parse also prints the
   `--end-of-options` flag, so the real-git test of a locked task ref
   fails too. The new component tests take 1 ms or less, and the new
   project test 1346 ms.
8. After the interrupted-lookup fix and the removal of each failed
   attempt: `worktree-test`, `worktree-base-fail-closed-test`,
   `worktree-locked-entry-test` and `executor-test` ran 84 tests and 319
   assertions, 0 failures and 0 errors. The source mutant of item 3.9,
   over `worktree-base-fail-closed-test` and `worktree-test`, was caught
   with 10 failures and 0 errors. The new real-git test takes 3603 ms.
9. After the interrupt checks at the origin and lock lookups: the
   same four namespaces ran 86 tests and 328 assertions, 0 failures and
   0 errors. The three source mutants of item 3.10, over
   `worktree-test`, were caught: the remote listing after an
   interrupted origin lookup, 1 failure; no interrupt check in
   `branch-failure`, 3 failures; the lock lookup with the flag set, 1
   failure.

## Size

MINIFORGE_PR_BUDGET_OVERRIDE: 755 reportable lines, over the 600
budget. The first pushed head, 097bfb1e61, counted 516. The rest are
fixes for review threads on this PR's own code, with their tests: the
base lookup read only as a commit, an interrupted lookup that starts no
other git and is not reported as a branch error, and a failed attempt
that leaves nothing behind.

## Deployment Plan

Merge after PR #3352, on which it is stacked. The workflow PR
(`fix/run-default-branch`) should merge soon after, so that a run that
names no branch, in a repository whose default branch is not "main",
resolves its default instead of failing closed.

## Related Issues/PRs

1. PR #3352 (`fix/worktree-provision-deadline`), the base of this PR.
2. `feat/workspace-fallback-event` (event-stream) and
   `fix/run-default-branch` (workflow), the other two PRs of this fix.
3. N11 §2.2 (time bounds), which PR #3352 implements for provisioning.

## Checklist

1. A typed anomaly, with catalog text, for each failure.
2. Tests for each case, with real git for the origin, no-origin and
   fallback cases.
3. Mutants that bring back the silent fallback and the branch name
   passed to `-b`.
4. The behaviour change is stated above.
5. What each failed attempt leaves is removed, with a real-git test
   for each leftover.
