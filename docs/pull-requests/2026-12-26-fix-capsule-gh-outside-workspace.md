<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(dag-executor): record where an OCI capsule's workspace is, and its repository

## Overview

This PR is stacked on PR #3444, which is stacked on PR #3440 and
PR #3387. It records what release needs to run its gh commands in an
OCI capsule outside the workspace. The release-executor PR stacked on
this one uses it.

1. Acquire records the capsule's workdir with its git remote
   (`recorded-remote`).
2. The environment metadata gains `:gh/outside-workspace? true` and
   `:repository`, the recorded remote's `host/owner/repo`
   (`remote-repository`). A remote that is not
   `https://<host>/<owner>/<repo>`, with an optional `.git`, gives no
   `:repository`. The repository part holds letters, digits, `.`, `_`
   and `-`, and may start with any of them, as `.github` and `-r` do;
   `.` and `..` name no repository and give none.
3. The config check before a credentialed command (`config-checked-exec`)
   reads the config of the workspace and of the directory the command
   runs in. After #3444's git version read, which runs once, in the
   recorded workspace, it lists the recorded workspace's config, then, when the
   command names a directory other than the workspace, that directory's,
   and refuses the command if
   either listing refuses. A directory passes as one in no repository
   (`outside-repository?`) only when its listing has nothing in a scope
   the capsule can write and `git rev-parse --git-dir`, run there with
   the listing's env and `LC_ALL=C` (`probe-opts`), exits non-zero
   and its stderr begins with git's `fatal: not a git repository`
   (`not-a-repository?`). A refusal that quotes the phrase elsewhere,
   as a dubious-ownership one can in its path, does not pass. git reads a
   remote from `.git/remotes` and `.git/branches` files, which the
   listing does not show. A success, a stop by the deadline or an
   interrupt, or any other failure means the directory is checked as
   the workspace is, so a repository there with no origin is refused.
   With no workspace recorded, it lists where the command runs, as
   before.

## Motivation

In an OCI capsule the task's code writes the workspace. Release's gh
commands will run outside it, in a directory with no repository, so the
repository has to come from the executor. The config check must still
list the workspace's config for a credentialed command run elsewhere,
and the config of the directory the command runs in.

## Changes in Detail

| File | Change |
|------|--------|
| `oci_cli.clj` | Acquire's metadata gains `:gh/outside-workspace?` and `:repository`; `execute!` passes the recorded workdir to the config check. |
| `oci_cli/capsule_git.clj` | New `remote-repository`; `recorded-remote` and `config-checked-exec` take the workdir; `config-checked-exec` also lists the command's own directory when the command names one that differs; `workspace-exec-fn` passes its own. |
| `oci_cli/capsule_config.clj` | `listing-opts` takes the workdir; new `writable`, `probe-argv`, `probe-opts`, `not-a-repository?`, and `outside-repository?`, true for a listing with nothing in a scope the capsule can write and a directory git finds in no repository. |
| `oci_cli_capsule_config_test.clj` | New `test-the-config-is-checked-in-the-workspace-and-where-the-command-runs`; the listing-opts test uses the new arity. |
| `oci_cli_security_gate_test.clj` | New `test-an-acquire-says-gh-runs-outside-the-workspace-against-its-repository` and `test-a-recorded-remote-names-its-repository-in-gh-s-form`; the recorded-remote test expects the workdir. |
| `environment_deadline_integration_test.clj` | `execute-with-credentials` passes `launch/default-workdir` to `recorded-remote`, as acquire does. |
| `capsule_config_integration_test.clj` | The recorded remote carries the workdir, as acquire records it; a command in a directory in no repository runs, and one in a nested repository that sets a key outside the allowlist is refused, as is one in a repository with an empty config whose origin is in a `.git/remotes` or `.git/branches` file. |

## Testing Plan

Run with a temporary `MINIFORGE_HOME` and a CI-like git config
(`GIT_CONFIG_NOSYSTEM=1`, `GIT_CONFIG_GLOBAL=/dev/null`).

1. New tests: a command in a nested repository that sets a key outside
   the allowlist, or sets no origin, is refused after the workspace's
   listing and the nested one's; a command in the workspace gets one
   listing and runs; a command in a directory in no repository gets
   both listings and git's repository check and runs; a repository
   whose listing has nothing writable is refused for its missing origin,
   and so is a directory whose check was stopped, interrupted or failed
   for another reason, also when its message quotes git's no-repository
   phrase in a path; with no workspace recorded, one listing runs
   where the command runs; acquire's metadata with and without a repo URL;
   `remote-repository` for accepted and refused URLs, including a
   repository that starts with `.` or `-`, and `.` and `..`.
2. The dag-executor namespaces this touches and their neighbours, and
   the Podman project test of the config check, which now also runs a
   command in a directory in no repository and one in a nested
   repository.
3. Mutants, each run and restored in one JVM.
4. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.

### Results

1. Nine namespaces, 226 tests, 0 failures, 0 errors:
   `oci-cli-test` 82, `oci-cli-security-gate-test` 39,
   `interface-test` 33, `executor-test` 26,
   `oci-cli-capsule-config-test` 20, `kubernetes-job-creation-test` 13,
   `oci-cli-fake-runtime-test` 9, `oci-cli-safe-workdir-test` 3,
   `capsule-config-integration-test` 1. The Podman test took 3868 ms
   and left no `mf-capsule-config-` container. Each new test took 5 ms
   or less.
2. Six mutants, each caught and restored: the listing taking the
   command's workdir; `execute!` passing only the command's workdir;
   `execute!` passing only the recorded one; no
   `:gh/outside-workspace?`; `remote-repository` returning nil; the
   recorded remote without its workdir.
3. clj-kondo: 0 errors, 0 warnings. stratum-lint passes.

After the second review's fixes (the second listing, and repository
names), with #3444's head 439bda61c0 merged:

1. Thirteen namespaces, 340 tests, 1619 assertions, 0 failures, 0
   errors: `oci-cli-test` 83, `release-executor.sandbox-test` 47,
   `oci-cli-security-gate-test` 39, `interface-test` 33,
   `workspace-test` 27, `executor-test` 26,
   `release-executor.core-sandbox-test` 25,
   `oci-cli-capsule-config-test` 20, `capsule-merge-test` 14,
   `kubernetes-job-creation-test` 13, `oci-cli-fake-runtime-test` 9,
   `oci-cli-safe-workdir-test` 3 and `capsule-config-integration-test`
   1. The Podman test took 5047 ms and left no `mf-capsule-config-`
   container. Each new or changed test took under 1 ms.
2. Twelve mutants, each caught and restored: the six above, and no
   second listing; a second listing in the workspace too; a directory
   in no repository never passing; one passing whatever it lists in a
   scope the capsule can write; the former repository pattern; `.` and
   `..` accepted as repositories.

With git's repository check in the second directory:

1. The same thirteen namespaces, 340 tests, 1639 assertions, 0
   failures, 0 errors. The Podman test, which now also runs a command
   in a repository with an empty config and its origin in a
   `.git/remotes` or a `.git/branches` file, and checks that git reads
   that origin, took 7303 ms and left no `mf-capsule-config-`
   container.
2. Eighteen mutants, each caught and restored: the twelve above, and
   the listing alone deciding (8 failures); the probe without
   `LC_ALL=C` (1); any failure taken as no repository (1); a stopped
   probe taken as no repository (2); the probe given the command's env
   (2); the probe run in the workspace (3).

After merging #3444 at af259d5f51, which carries #3387's trusted
`PATH`, with a second listing only when the command names a workdir
that differs (thread 5062396722):

1. The thirteen namespaces and `capsule-path-integration-test`, 342
   tests, 1664 assertions, 0 failures, 0 errors. The config check's
   Podman test took 8914 ms and the `PATH` one 5567 ms, and neither left
   a container.
2. Twenty mutants, each caught and restored: the eighteen above; the
   probe given the command's `PATH` (1 failure); a second listing when
   the command names no workdir (2).

After the review of deed8dc548 (threads 5062976197 and 5062976220):

1. The fourteen namespaces and `environment-deadline-integration-test`,
   366 tests, 1737 assertions: 0 failures and 1 error, in
   `environment-deadline-integration-test`. Its
   `a-command-past-its-deadline-is-stopped-with-its-children-test`
   found no child pid file, and
   `a-slow-pod-lookup-comes-out-of-the-command-budget-test` ended at
   the pod lookup. Neither calls `execute-with-credentials`, the one
   function this PR changes there. That namespace alone then ran
   twice: 24 tests and 72
   assertions each time, 0 failures, 0 errors. `oci-cli-capsule-config-test`
   ran 21 tests; the changed one took 4 ms.
2. Twenty-one mutants, each caught and restored: the twenty above, the
   any-failure one changed to match the new test, and the phrase
   matched anywhere in stderr (1 failure).
3. clj-kondo over `components/dag-executor` and
   `projects/miniforge/test` finds no call to `recorded-remote` with
   the old arity.

After merging #3444 at 717f2565b4 and then 618df0c242, which bring
the git version read into `config-checked-exec`, step-named texts for a
stopped version read or listing, #3387's path roots and key redaction,
and main's cljfmt formatting:

1. Three conflicts. In `config-checked-exec` the version read runs
   once, in the recorded workspace, after `selector-env-failure` and
   before the listings. `findings` keeps this PR's `writable` call and
   #3444's redacting `named`. `oci_cli.clj` keeps this PR's recorded
   remote and two-directory call. The two-directory test's stand-in
   answers the version read, and each expected command list starts
   with it.
2. Eighteen namespaces, 380 tests, 1 failure, 0 errors. The failure
   was `a-command-keeps-default-int-and-quit-test` in
   `environment-deadline-integration-test`, whose INT case failed in the
   three runs started as a detached shell job, which starts with SIGINT
   ignored. That namespace then ran twice from a normal launch: 24 tests
   and 72 assertions each time, 0 failures, 0 errors.
   `oci-cli-capsule-config-test` ran 24 tests and `oci-cli-test` 85. The
   config check's Podman test took 3770 ms and left no container.
3. Six mutants, each caught and restored: the version read dropped (33
   failures, then 48 after 618df0c242); the version read run in the
   command's directory (4); the second listing dropped (12); the
   redaction dropped (3); the version read passing the listing's step
   (12); the version read's two keys swapped (6).

## Deployment Plan

No configuration change. Until the release-executor PR stacked on this
one lands, nothing reads the new metadata.

## Related Issues/PRs

1. PR #3387: the config check and the locks before a credentialed
   command.
2. PR #3444: persist and restore run through the same check. This PR is
   stacked on it.

## Checklist

1. [x] Apache header present on the changed Clojure files.
2. [x] No new user-facing text.
3. [x] stratum-lint passes on the changed files without warn mode.
4. [x] The new tests take under 100 ms and stay in the component.
5. [x] Results recorded above.
