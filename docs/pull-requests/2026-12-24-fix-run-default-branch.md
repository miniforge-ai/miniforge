<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): start an unnamed run from the repository's default branch

## Overview

1. A run that names no branch started from a fixed "main"
   (`runner-preparation/acquire-environment`). It now starts from the
   repository's default branch (`default-branch/resolve-default`): the
   branch `refs/remotes/origin/HEAD` names, else the branch checked out,
   or `HEAD` for a detached checkout. The run's opts record the source
   as `:branch-source` (`:named`, `:origin-head` or `:current-branch`).
   A governed run clones the remote, so its default is the remote's
   branch name. A local run cuts its worktree from a ref in the host
   repository, so when the host has no local branch of that name, its
   default is the remote-tracking ref, such as `origin/develop`.
2. A worktree its executor made other than at its base, recorded as
   `:fallback` in its metadata, is reported once the run has its
   environment: a warning on the environment log and a
   `:workspace/fallback` event (`notifications/warn-workspace-fallback!`).
   A governed capsule's record carries its host worktree's fallback as
   `:worktree-fallback`.
3. `acquire-execution-environment!` passes `:execution-mode` in the
   env-config, so the worktree executor can tell a governed run's
   placeholder worktree from a local run's.

This changes behaviour in two ways:

1. A repository whose default branch is not "main" worked only because
   a worktree that could not be cut from "main" fell back, without a
   word, to the host's HEAD. With the dag-executor PR, a local run whose
   base is missing fails with a typed error. Without this PR, every
   local run there that names no branch would then fail.
2. A repository with no `refs/remotes/origin/HEAD`, as when a repository
   made locally is pushed after `git remote add origin`, or whose remote
   is not named `origin`, now starts an unnamed run from the branch
   checked out, not from "main". `git remote set-head origin --auto`
   sets `origin/HEAD`.

## Motivation

`provision/create-empty-worktree` falls back to `git worktree add
--detach <path>` when it cannot create the task branch, and returns ok.
In local mode the task then runs on the host's HEAD, not its base, and
nothing says so. The fix is three PRs, one stratum each:

1. event-stream (`feat/workspace-fallback-event`): the
   `:workspace/fallback` event. This PR is stacked on it.
2. dag-executor (`fix/worktree-base-fail-closed`, stacked on PR #3352):
   a base only origin has is used at origin's sha; otherwise local mode
   fails closed, naming the base branch, and governed mode keeps the
   fallback for its placeholder and records it as `:fallback`.
3. This one (workflow): the default branch, the report of a recorded
   fallback, and `:execution-mode` in the env-config.

### Where "main" is still a default

Found with `git grep '"main"'` over `components/*/src` and
`bases/*/src` on main:

1. `workflow` `dag-plan/default-spec-branch`: the run's `:branch`, else
   "main". After this PR, a run that acquired its environment always
   carries its branch, so "main" applies only to a run whose
   environment was acquired before it or that runs without one.
2. `dag-executor` worktree executor `acquire-environment!`: the
   env-config's `:branch`, else "main". The workflow now passes the
   resolved branch; other callers keep "main", which fails closed after
   the dag-executor PR when the repository has no "main".
3. `dag-executor` `capsule-git/bootstrap-workspace!`: the env-config's
   `:branch`, else "main", for `git clone --branch`. The workflow now
   puts the resolved branch in the governed env-config's `:branch`, so a
   capsule reaches "main" only when the run names no branch and its
   `:repo-path` is not a git repository, where `resolve-default` gives
   nil. There the clone fails when the remote has no "main", and clones
   "main" when the remote's default is another branch. A governed run
   of a detached checkout with no `origin/HEAD` resolves to "HEAD",
   which `git clone --branch` refuses ("Remote branch HEAD not found in
   upstream origin"), so it fails rather than clone the wrong branch.
   A follow-up dag-executor PR, `fix/capsule-clone-remote-default`,
   removes this literal: with no `:branch`, the capsule clones without
   `--branch`, so the remote's HEAD decides, and reads `:base-branch`
   from the clone.
4. `dag-executor` `archive/default-base-ref`: "main", for direct callers
   of `archive-bundle!` only.
5. `cli` `workflow-runner` (governed spec runs):
   `(or (:spec/branch spec) "main")`. A governed run of a repository
   whose default branch is not "main" clones "main" into its capsule,
   since this literal reaches `bootstrap-workspace!` as `:branch`: it
   fails when the remote has no "main" and clones the wrong branch when
   it has one. Not changed here, since it is the CLI base's
   stratum. A follow-up PR passes no branch when the spec names none,
   so `default-branch/resolve-default` decides it, as for every other
   run.
6. `cli` `sandbox-clone-target/infer-branch`: the spec's branch, else the
   checked-out branch from the spec context, else "main".
7. `release-executor` `git/create-branch!` reads `origin/HEAD` and falls
   back to "main" only when it is unset; `git/create-pr!` and
   `sandbox/create-pr!` use "main" when no base is given.
8. `compliance-scanner` `execute/push-and-open-pr!` (`--base main`) and
   `execute-git` (`git fetch origin main`), and `pr-lifecycle`
   `merge/rebase-pr!` (`git fetch origin main`).
9. `repo-dag`: `:repo/default-branch` defaults to "main" in its schema
   and in `core`, as a repository's declared default.

## Changes in Detail

| File | Change |
|------|--------|
| `default_branch.clj` (new) | `resolve-default`: `origin/HEAD`'s branch, else the current branch, with its source; nil outside a repository. |
| `runner_preparation.clj` | `acquire-environment` resolves the branch when none is named, and returns `:branch-source` in the opts. |
| `runner_environment.clj` | The env-config carries `:execution-mode`. `warn-acquired-egress!` becomes `warn-acquired!`: egress for governed runs, as before, and a fallback for either mode, releasing the environment if a warning throws. |
| `governed_environment.clj` | `attach-capsule` copies the host worktree's `:fallback` to the capsule record as `:worktree-fallback`. |
| `environment_notifications.clj` | `warn-workspace-fallback!`. |
| `boundary/environment.clj` | `publish-workspace-fallback!`, which keeps fatal causes as `publish-open-egress!` does. |
| `messages/en-US.edn` | `:env/workspace-fallback`. |
| `runner_test.clj` | `run-pipeline-threads-acquired-default-branch-test` stubs the default and expects it, with its source, in place of "main". |
| `runner_preparation_test.clj` | Two tests of the branch choice. |
| `default_branch_test.clj`, `workspace_fallback_notice_test.clj` (new) | Component tests, git and the executor stubbed. |
| `projects/miniforge/test/.../default_branch_integration_test.clj` (new) | The default read from real git repositories. |

The default is read with at most two local git reads (`symbolic-ref`,
then `rev-parse`) through `boundary/git`, with no time bound, as
`boundary/head-sha` reads a worktree's HEAD.

### Why a local run's default can be `origin/develop`

With git 2.54, `git worktree add -b task <path> develop`, where
`develop` exists only as `origin/develop`, creates and checks out a
local `develop` tracking `origin/develop`, not `task`, and exits 0. This
was reproduced with `GIT_CONFIG_GLOBAL=/dev/null` and
`GIT_CONFIG_NOSYSTEM=1`. The worktree executor passes the base branch
as that last argument, so a default of `develop` in that repository
would put the task's commits on a new local `develop`. The
remote-tracking ref has no such guess: `git worktree add -b task <path>
origin/develop` puts the worktree on `task`, which
`default-branch-integration-test` checks. A branch the run names that
exists only on the remote still reaches that guess; the dag-executor PR
handles it.

## Testing Plan

Run with a temporary `MINIFORGE_HOME`:

1. `default-branch-test` (new): `origin/HEAD`'s branch, without its
   `origin/`, without reading the current branch; for a local run with
   no local branch of that name, the remote-tracking ref; for a governed
   run, the remote's name without asking for a local branch; the
   current branch without `origin/HEAD`, in either mode, and `HEAD` for
   a detached checkout; nil outside a repository or when git prints
   nothing.
2. `runner-preparation-test`: a branch named in the opts or the input is
   used and nothing is resolved; with none, the default of the given
   repository, or of `.`, for the run's mode, is used and its source
   recorded; with no default, no branch is passed.
3. `workspace-fallback-notice-test` (new): a governed run reports its
   host worktree's fallback, naming the worktree, in a warning with the
   catalog's text and an event with the run id and the record; a local
   run reports its worktree's; a worktree made at its base reports
   nothing; a report interrupted while publishing releases the capsule
   and its worktree, or the local worktree, and propagates.
4. `default-branch-integration-test` (new, project): a clone's default is
   its remote's, not the branch checked out; with its local branch
   deleted, a local run's default is `origin/develop`, a worktree cut
   from it is on its task branch, and a governed run's default is still
   `develop`; a repository without `origin/HEAD` gives its branch, or
   `HEAD` when detached; a directory that is not a repository gives nil.
5. The workflow component's test namespaces, including
   `environment-notifications-test` and `runner-test`.
6. Mutants: `resolve-default` ignoring `origin/HEAD`; `resolve-default`
   giving the remote's name to a local run with no local branch; an
   unnamed run's base back to "main"; the branch's source not recorded;
   `attach-capsule` not copying the fallback; the fallback not
   reported; and the `:workspace/fallback` event not published. Each
   must fail a test above.
7. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.

Results: the workflow component's test namespaces and the new project
test, 1366 tests and 5828 assertions. One test failed:
`runner-checkpoint-test`'s
`the-announced-path-is-absolute-for-a-relative-root` (1 failure, 1
error), which fails the same way on main on this host and is outside
this change. The first run of `default-branch-integration-test` errored
in its fixture, which ran `git -C` on a directory it had not made; with
the fixture fixed, the four namespaces of items 1 to 4 ran 20 tests and
58 assertions with 0 failures and 0 errors. The integration tests take
367 ms, 174 ms and 42 ms; the other new tests 6 ms or less. All seven
mutants were caught (8, 2, 15, 4, 5, 8 and 6 failed assertions).

## Deployment Plan

Merge after `feat/workspace-fallback-event`. It can merge before or
after the dag-executor PR: until that lands, no worktree records a
fallback, so nothing is reported, and the default branch applies alone.

## Related Issues/PRs

1. `feat/workspace-fallback-event`: the event this PR publishes.
2. `fix/worktree-base-fail-closed`: records `:fallback` and fails local
   runs closed.
3. PR #3352 (`fix/worktree-provision-deadline`): the provisioning code
   the dag-executor PR changes.

## Checklist

- [x] Apache 2.0 header on new files
- [x] User-facing text in the message catalog
- [x] `bb lint:stratum-files` passes without warn mode
- [x] clj-kondo clean on changed files
- [x] Tests of 100 ms or more under `projects/miniforge/test`
- [x] Behaviour change stated
