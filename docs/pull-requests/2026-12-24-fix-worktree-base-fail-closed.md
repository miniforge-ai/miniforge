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

1. The base is resolved as given (`git rev-parse <base>`), else as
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

PR #3352's head a830d754f is merged in. Its `interrupted?` step sits in
the attempt loop between a made worktree and a retry: an interrupted
add is removed and thrown, and any other failed add is retried, so the
last one still reaches `branch-failure`. A lock failure is neither exit
130 nor an interrupt, so the refusal still names the lock file. Its
interrupted-add test gives the stubbed git a base sha
(`git-mock/with-base`) and passes the options map.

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
4. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.

The tests this PR adds, or whose assertions or `testing` text it
changes, follow the testing standard: `test-<behavior>` names and
"given … → …" strings. About 15 tests in `worktree-test` change only by
wrapping their git mock in `git-mock/with-base`, which answers the new
base lookup; they keep their names.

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
