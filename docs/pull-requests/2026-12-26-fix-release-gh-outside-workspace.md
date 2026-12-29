<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(release-executor): run an OCI capsule's gh commands outside its workspace

## Overview

This PR is stacked on PR #3496, which records an OCI capsule's
workspace and repository at acquire. In an OCI capsule the task's code
writes the workspace. This PR has release run its gh commands in that
capsule outside the workspace, against the repository the executor
recorded.

1. The phase's publish context copies `:gh/outside-workspace?` and the
   recorded `:repository` from the environment metadata into the
   release state, and `core/gh-opts` passes them with GH_TOKEN to each
   sandbox gh command.
2. Two new namespaces run each such command:
   1. `sandbox/temp_dir.clj`: `mktemp -d /tmp/mf-gh.XXXXXXXX`, with no
      credential, makes a fresh directory. The command runs there with
      `GIT_CEILING_DIRECTORIES=/tmp`, so git's repository search stops at
      `/tmp`. `rm -rf` removes the directory afterwards, with no
      credential, even when gh fails or throws, and with an interrupt
      pending, which is cleared while rm runs and set again after. A directory that cannot
      be made fails the call, and the command does not run
      (`:gh-temp-dir-unusable`).
   2. `sandbox/gh.clj` runs a gh command there when the opts say gh
      runs outside the workspace, without the gh keys in its opts. A
      command about one repository names it with `-R`. With no recorded
      repository, or one that is not a `host/owner/repo` name as the
      acquire records them, the call fails before any command runs
      (`:gh-repository-unknown`).
3. `check-gh-auth!`, `find-pr!`, `create-pr!`, the reuse of an existing
   PR and `edit-pr-body!` run through `sandbox/gh.clj`.
4. `step-create-pr` gives sandbox `create-pr!` the release branch as
   `:head-branch`. Outside the workspace that is the `--head`, and the
   workspace is not read; a call without one fails before gh runs. In
   the workspace, `--head` names it with the owner of origin's push
   URLs, as before, and it replaces the read of the checked-out branch.
   A PR gh says already exists is found with `gh pr list --head <branch>
   --base <base>` (`pr-lookup/open-pr-lookup`, moved from `git.clj`).

Executors that do not set `:gh/outside-workspace?` run gh as before.

## Motivation

gh reads the git repository it runs in: its remotes, to pick the
repository, and its config. In an OCI capsule that repository is the
workspace, which the task's code writes. Outside it, gh reads neither,
and the repository comes from the executor.

## Behavior change

An OCI capsule records no repository when it was acquired with no
`:repo-url`, or when the remote is not `https://<host>/<owner>/<repo>`
(an http URL, a port, a longer path). Release's gh commands in it now
fail with `:gh-repository-unknown` instead of resolving the repository
from the workspace's remotes.

## Changes in Detail

| File | Change |
|------|--------|
| `sandbox/temp_dir.clj` | New: `run-in-fresh-dir`, which makes, uses and removes one command's directory. |
| `sandbox/gh.clj` | New: `run-in-temp-dir`, `run-against-repository`, `repository-name`, `with-repository`. |
| `sandbox/commands.clj` | `check-gh-auth!`, `reuse-existing-pr!` and `edit-pr-body!` run through `sandbox.gh`; reuse takes `{:head-branch :head :repository :base}`. |
| `sandbox.clj` | `find-pr!` and `create-pr!` run through `sandbox.gh`; `create-pr!` takes `:head-branch` and gives the reuse lookup the repository origin pushes to; outside the workspace `look-up-head` reads nothing. |
| `pr_lookup.clj` | `open-pr-lookup`, moved from `git.clj` and made public. It picks the open PR whose head is in `:repository`. |
| `git.clj` | Uses `pr-lookup/open-pr-lookup`. |
| `core.clj` | New `gh-opts`; `release-state` takes the gh keys from the context; the gh auth check and the merged-PR lookup use `gh-opts`. |
| `pipeline.clj` | `step-create-pr` and `step-update-pr-body` use `gh-opts`; sandbox `create-pr!` gets `:head-branch`. |
| `messages/en-US.edn` | Three messages. |
| `deps.edn` | Lists `resource-cleanup`, whose `holding-interrupt` `sandbox/temp_dir.clj` uses. |
| `phase-software-factory/release_publish.clj` | `build-publish-context` copies the gh keys from the environment metadata. |
| Tests | New `sandbox_temp_dir_test.clj`, `sandbox_gh_test.clj` and their shared `sandbox_gh_support.clj`; new tests in `release_publish_test.clj` and `runner_preparation_test.clj`; `sandbox_test.clj` reads the reuse lookup's argv. |

The files without a component name are in `release-executor`.

## Testing Plan

Run with a temporary `MINIFORGE_HOME` and a CI-like git config
(`GIT_CONFIG_NOSYSTEM=1`, `GIT_CONFIG_GLOBAL=/dev/null`).

1. `sandbox_temp_dir_test.clj` (new): mktemp and rm get only the
   deadline; the command gets the directory, its env and
   `GIT_CEILING_DIRECTORIES=/tmp`; the directory is removed after a
   failing or throwing command; a failed or stopped mktemp, or one
   printing another path, runs neither the command nor rm; after a
   command that returns with the thread's interrupt set, rm runs with
   the flag clear, and the flag is set again after.
2. `sandbox_gh_test.clj` (new):
   1. A command in the workspace runs once with its opts.
   2. Outside it, gh runs in a fresh directory without the gh keys.
   3. `-R` for a string and an argv command; a missing or malformed
      repository, `.` and `..` among them, runs no command; a repository
      starting with `.` or `-` is named with `-R`.
   4. `create-pr!` outside the workspace: `--head` and `-R`, no
      workspace reads; refused without a head branch; an existing PR
      found with `gh pr list` against the repository.
   5. `create-pr!` in the workspace with a head branch: no read of the
      checked-out branch, `--head` named with the push URL's owner; an
      existing PR reused from the repository origin pushes to, not the
      base repository's PR from a branch of that name.
   6. `find-pr!`, `edit-pr-body!` and `check-gh-auth!` each run in their
      own directory, removed after.
   7. `gh-opts`, `release-state`, and `step-create-pr` passing
      `:head-branch` and the gh keys.
3. `release_publish_test.clj` (new test): the publish context's gh keys.
4. `runner_preparation_test.clj` (new test): a resumed run takes the
   fresh environment metadata over the checkpoint's.
5. The namespaces this touches and their neighbours.
6. Mutants, each run and restored in one JVM.
7. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.

### Results

1. Sixteen namespaces, 268 tests, 0 failures, 0 errors:
   `core-pipeline-test` 69, `sandbox-test` 47, `release-test` 35,
   `git-test` 31, `core-sandbox-test` 25, `release-retry-test` 9,
   `step-update-pr-body-test` 9, `runner-preparation-test` 9,
   `sandbox-gh-test` 8, `pr-body-test` 6,
   `release-write-redaction-test` 5, `pr-lookup-test` 4,
   `release-publish-test` 4, `sandbox-temp-dir-test` 2, `git-env-test` 2,
   `pr-redaction-test` 2. The new tests took 40 ms or less, cold.
2. Twenty-one mutants, each caught and restored:
   1. `temp_dir.clj`: no `GIT_CEILING_DIRECTORIES`; no `rm`; any
      characters after the template's prefix; any prefix; mktemp given
      the whole opts.
   2. `gh.clj`: no `-R`; the repository unchecked; no fresh directory
      outside the workspace; the gh keys kept in the opts.
   3. `sandbox.clj`: no refusal without a head branch; the workspace
      read outside it; `create-pr!` and `find-pr!` not routed through
      `sandbox.gh`.
   4. `commands.clj`: the reuse lookup, the auth check and the PR body
      edit not routed through `sandbox.gh`.
   5. `pipeline.clj`: no `:head-branch`. `core.clj`: `gh-opts` without
      the gh keys; `release-state` not taking them.
   6. `release_publish.clj`: no `:gh/repository`.
      `runner_preparation.clj`: the checkpoint's metadata over the fresh
      one.
3. clj-kondo: 0 errors, 0 warnings. stratum-lint passes.
4. After merging #3496 at deed8dc548: the sixteen namespaces, with
   #3496's `oci-cli-capsule-config-test` 21, `oci-cli-test` 83,
   `oci-cli-security-gate-test` 39, `capsule-config-integration-test` 1
   and `capsule-path-integration-test` 1, ran 413 tests and 1772
   assertions, with 0 failures and 0 errors. The 21 mutants of item 2
   were each caught again, and no test container was left.
5. After merging main 20dee4998b through the stack: the namespaces of
   item 4 and `environment-deadline-integration-test` ran 448 tests and
   1877 assertions, with 0 failures and 0 errors. With main's tests and
   the new reuse test, `core-pipeline-test` has 71, `sandbox-test` 49,
   `git-test` 32, `release-retry-test` 11, `runner-preparation-test` 10,
   `sandbox-gh-test` 9 and `pr-lookup-test` 6. 25 mutants were each
   caught and restored: the 21 of item 2, with the `find-pr!` and
   `runner_preparation.clj` ones rewritten for main's layout of that
   code, and four for the merge: the reuse lookup given no
   `:repository`, `open-pr-lookup` picking the base repository's PR,
   `find-pr!` taking any repository's PR, and `look-up-head`'s reads not
   bounded.
   `capsule-config-integration-test` and `capsule-path-integration-test`
   need a task image, which is not present here, and skipped.
6. For the review of 5260c0d069: `core-pipeline-test` 71,
   `sandbox-test` 49, `core-sandbox-test` 25, `sandbox-gh-test` 10,
   `step-update-pr-body-test` 9, `pr-lookup-test` 6 and
   `sandbox-temp-dir-test` 3 ran 173 tests and 572 assertions, with 0
   failures and 0 errors; the new tests take 1 ms or less. Three
   mutants were each caught and restored: the repository again required
   to start with a letter, digit or `_`; `.` and `..` accepted; and `rm`
   run with the interrupt pending.
7. For the review of 8bc642c0c0: the same seven namespaces ran 174
   tests and 578 assertions, with 0 failures and 0 errors;
   `sandbox-temp-dir-test` now has 4 tests, and the new one takes under
   1 ms. Two mutants were each caught and restored: the `/` fallback
   dropped, and the ceiling set to the directory itself. A third, which
   restores `java.io.File`, passes on this POSIX host, which cannot tell
   it apart (see the review of 8bc642c0c0).
8. After merging PR #3496's head afcb71be1b, which carries #3444's git
   version read and step-named stop texts, #3387's path roots and key
   redaction, and main's cljfmt formatting, with no conflicts: the same
   seven namespaces and `runner-preparation-test` ran 184 tests and 606
   assertions, with 0 failures and 0 errors. The two posix-parent
   mutants were again caught and restored, and the `java.io.File` one
   again passes on this POSIX host.

### Review of 5260c0d069

1. `repository-name` accepts the names `capsule-git/remote-repository`
   records at acquire: the repository may start with `.` or `-`, as
   `github.com/o/.github` does, and is not `.` or `..`.
2. `run-in-fresh-dir` runs its `rm -rf` through
   `cleanup/holding-interrupt`, so a gh command that returns with the
   thread's interrupt set still has its directory removed.

### Review of 8bc642c0c0

`in-dir-opts` takes git's ceiling from `posix-parent`, which reads the
sandbox path by POSIX rules on any host: what comes before its last
`/`, or `/` for a directory directly under `/`. It no longer uses
`java.io.File`, whose parent of `/tmp/mf-gh.<x>` on a Windows host is
`\tmp`. A mutant that restores `java.io.File` passes the tests here:
on a POSIX host `java.io.File` reads the path by the same rules, so this
host cannot tell the two apart.

### Merge with main

The merge with D1 brought in main's change to `open-pr-lookup`, which
picks the open PR by the repository origin pushes to, and to the
sandbox's `look-up-head` and `find-pr!`. This PR had moved
`open-pr-lookup` to `pr_lookup.clj`, so the moved copy takes the
`:repository` picker. `look-up-head` keeps main's argument order and
deadline and this PR's outside-workspace case. `find-pr!` keeps main's
repository filter and runs through `sandbox.gh`. `create-pr!` passes the
repository to the reuse lookup, and a new test checks it.

### Size

`bb pr-budget` counts 651 reportable lines against PR #3496's head, over
its 600 line limit. The PR counted 578 before the merge with main, and
607 before the review of 5260c0d069, whose two fixes add 30, 24 of them
tests. The merge adds 15: 14 in `sandbox.clj`, where this PR's sandbox gh path
takes main's choice of PR by origin's push repository, and 1 in
`git.clj`, whose `open-pr-lookup`, which this PR removes, has one more
docstring line on main. The test of that reuse adds 14. The review of
8bc642c0c0 adds 14, 6 of them tests.

MINIFORGE_PR_BUDGET_OVERRIDE: 29 lines adapt to main's choice of PR by push repository; 44 fix review findings.

## Deployment Plan

No configuration change. See Behavior change for an OCI capsule with no
recorded remote.

## Related Issues/PRs

1. PR #3496: records the workspace and repository this PR reads. This
   PR is stacked on it.
2. PR #3440: release's `gh` commands ask for the config check.
3. PR #3449: `git/create-pr!` takes `:head-branch`; the sandbox now
   takes it too.

## Checklist

1. [x] Apache header present on the new Clojure files.
2. [x] New user-facing text is in the message catalog.
3. [x] stratum-lint passes on the changed files without warn mode.
4. [x] The new tests take under 100 ms and stay in their components.
5. [x] Results recorded above.
