<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(dag-executor): launch a git helper container next to each OCI capsule that has a repository

## Overview

Acquire now launches a second container, the git helper, next to each
OCI capsule whose env config has a `:repo-url`, before the clone. Later
changes run the git and gh commands that use the repository credential
in it; in this change it runs only its git version check.

1. The helper runs from its own image, the `:git-helper` entry of
   `images.edn`, built from `Dockerfile.git-helper` and never pulled:
   Alpine 3.25 by its index digest, with git 2.56.1-r0,
   openssh-client-default 10.6_p2-r0 and ca-certificates 20261020-r0,
   each version pinned, and gh 2.107.0, checked by sha256. curl, which
   fetches gh, is installed only in the build stage and is not in the
   image.
2. It runs as uid and gid 10001, not the capsule's 1000, on a network
   of its own (`network/create-network!`), with `--ipc=private`, no
   mount, no pid or ipc namespace of another container, a read-only
   root, `--cap-drop=ALL`, no-new-privileges, and only a `noexec` /tmp
   writable. Its memory, CPU and process limits are its own.
3. It carries the capsule's launch-attempt label and is removed by it,
   then its network. Release removes it once the capsule is gone, and a
   failed acquire after it started removes it too.
4. Its git must be 2.56 or later (`git-version/floors` :bundle-fsck),
   the git its image pins,
   or the helper is removed and the acquire fails
   (`:git-helper/git-too-old`).
5. Its settings are `config/dag-executor/runtime/git-helper.edn` over
   `git-helper-settings/default-settings`, checked against a malli
   schema. A setting that does not match fails the acquire naming its
   key, and a uid equal to the capsule's is refused.

## Motivation

Commands that use the repository credential are to run in a container
that holds no checkout of the agent's and shares no namespace, mount or
user with the capsule. The executor will move commits between the two
as git bundles. A bundle's objects are checked on fetch only from git
2.53 here: on git 2.43.7 a fetch from a bundle holding a tree entry
named `.git`, or a commit whose author has no email, succeeded with
`transfer.fsckObjects` and `fetch.fsckObjects` set; 2.53.0 and 2.54.0
refused both, and so does the image's 2.56.1. The floor is the image's
version, so a helper running an older git is refused.

## Changes in Detail

| File | Change |
|------|--------|
| `oci_cli/git_helper.clj` (new) | `helper-for`, `run-argv` (the runtime's `:no-pull` flag is one argument), `network-refusal`, `version-refusal`, `gate-refusal`, `remove!`, `start!`, `launch!`. |
| `oci_cli/git_helper_settings.clj` (new) | `default-settings`, `Settings`, `settings`, `tmpfs-options`. |
| `config/dag-executor/runtime/git-helper.edn` (new) | The packaged settings. |
| `executor/docker/Dockerfile.git-helper` (new) | The helper image: Alpine 3.25 by index digest; git, openssh-client-default and ca-certificates at pinned versions; gh 2.107.0 from a build stage that installs curl 8.24.0-r0 and checks the tarball's sha256. |
| `runtime/images.edn` | The `:git-helper` entry. |
| `oci_cli/git_version.clj` | The `:bundle-fsck` floor, 2.56, the image's git; `version` and `at-least?`; `below?` reads `version`. |
| `oci_cli/launch.clj` | `keep-alive-command` is public: the helper stops by the capsule's time limit. |
| `oci_cli.clj` | The record's `git-helpers` atom; acquire launches the helper for a repository, records it, and removes it when a later step fails; release removes it after the capsule. |
| `runtime/messages/en-US.edn` | Six messages for the helper's refusals. |
| `oci_cli_git_helper_test.clj` (new) | The helper's unit tests. |
| `git_helper_runtime_version_test.clj` (new, project) | The runtime version check against a stand-in CLI, which starts a process per call. |
| `git_helper_image_integration_test.clj` (new, project) | On Podman, the helper launched from the built image: its confinement, its packages, and its git refusing crafted bundles. |
| `oci_cli_security_gate_test.clj` | Acquires with a repository stub `git-helper/launch!`; a new test covers acquire and release with the helper. |
| `images_test.clj`, `dockerfile_pins_test.clj` | The `:git-helper` entry and its Dockerfile. |

### Known limits

1. On Podman the helper's network is created with the registry's
   `--opt isolate=strict` and `--interface-name`. These were run on
   Podman 5.8.3 only, the registry's `:isolated-network-qualified`
   `:min-version`, so the acquire of a capsule with a repository refuses
   an older Podman, or one whose `info` it cannot read, with
   `:git-helper/runtime-too-old` naming both versions, before anything
   is created. Docker gets a network with no options.
2. The helper's /tmp is 768 MiB and its memory limit 1024 MiB, since
   tmpfs pages count toward the limit. A full-history bundle of this
   repository's main branch measures 34.4 MiB (36,077,452 bytes); the
   bundle cap the transfer adds is 256 MiB, and /tmp holds the bundle
   and the pack fetched from it.
3. The Kubernetes executor launches no helper.

### Size

The PR has 799 reportable lines, over the 600 budget:

1. Source, 369: `git_helper.clj` 182, `oci_cli.clj` 85,
   `git_helper_settings.clj` 61, `git_version.clj` 39 and `launch.clj` 2.
2. Tests, 379: `oci_cli_git_helper_test.clj` 164,
   `git_helper_image_integration_test.clj` 90,
   `oci_cli_security_gate_test.clj` 65, `git_helper_runtime_version_test.clj`
   53, `images_test.clj` 5 and `dockerfile_pins_test.clj` 2.
3. `Dockerfile.git-helper`, 51.

The helper, its image and the executor's launch and release of it are
one change. Without the wiring `launch!` has no caller; without the
image the wiring has nothing to start.

MINIFORGE_PR_BUDGET_OVERRIDE: the helper, its image and its wiring are one change; 379 of the 799 lines are tests.

## Testing Plan

Run with a temporary `MINIFORGE_HOME` and a CI-like git config
(`GIT_CONFIG_NOSYSTEM=1`, `GIT_CONFIG_GLOBAL=/dev/null`).

1. `oci-cli-git-helper-test` (new): the packaged settings are valid and
   name a uid that is not the capsule's; a bad setting is refused naming
   its key; the run argv on Podman and Docker is all strings, passes
   `--pull=never` as one argument, joins only the helper's network as
   uid 10001 with private ipc and mounts nothing; the git
   floor; the gate refuses an image not pinned by digest; a launch
   starts the helper and checks its git; a failed launch removes what it
   made, and so does a start stopped by a throw, which is rethrown; a
   Podman older than 5.8.3, a prerelease, or no version is refused
   naming both versions; a helper whose container stays keeps its
   network.
2. `git-helper-runtime-version-test` (new, project test): against a
   stand-in runtime CLI, Podman 5.7.2, or `info` output it cannot read,
   is refused before any network or container; 5.8.3 passes the check;
   Docker reads no version.
3. `test-a-capsule-with-a-repository-gets-a-git-helper-released-with-it`
   (new, `oci-cli-security-gate-test`): a repository's acquire launches
   and records the helper, one with no repository launches none, a
   failed bootstrap removes it, and release removes it after the
   capsule and keeps it recorded while its removal fails.
4. The dag-executor namespaces this touches: `oci-cli-git-version-test`,
   `images-test`, `dockerfile-pins-test`, `oci-cli.network-test`,
   `oci-cli-test`, `oci-cli-security-gate-test`,
   `oci-cli-fake-runtime-test`, `oci-cli-safe-workdir-test`,
   `registry-test`, `interface-test`, `capsule-merge-test`.
5. `git-helper-image-integration-test` (new, project test), on Podman
   against the built image, which it never builds or pulls: `launch!`
   starts the helper, which runs as 10001:10001 with no capability, a
   read-only root, private ipc and pid namespaces, no-new-privileges, no
   mount and only its own network (`podman inspect`); its git is 2.56.1
   and gh runs; git, openssh-client-default and ca-certificates are
   installed and curl is not (`apk info`); and its git,
   with `transfer.fsckObjects`, refuses a bundle with a tree entry named
   `.git` and one with a commit whose author has no email, fetching
   nothing, and fetches a plain one.
6. Mutants, each run and restored in one JVM.
7. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.

### Results

The image was built with `podman build --pull=never` on Podman 5.8.3,
linux/arm64. Its ID is
`sha256:d83f249f1e52065490f0e940d257cdf388fd14369d3c63744fc0f65d41fef710`,
67,146,986 bytes. The build's sha256 check of the gh tarball passed, and
the final stage installed 19 packages, 26.2 MiB. In the image git is
2.56.1, gh 2.107.0 and ssh OpenSSH_10.6p2, and curl is not installed.

1. The first run of item 5 failed: `run-argv` spliced the `:no-pull`
   flag, a string, into the argv as characters, and the run stopped
   with "array element type mismatch". `run-argv` now passes it as one
   argument, and item 1 checks that every argument is a string.
2. Items 1 to 5: 222 tests over 14 namespaces, 1295 assertions, 0
   failures, 0 errors: `oci-cli-test` 80, `oci-cli-security-gate-test`
   38, `interface-test` 33, `capsule-merge-test` 14, `registry-test` 12,
   `oci-cli-git-helper-test` 10, `oci-cli.network-test` 9,
   `oci-cli-fake-runtime-test` 9, `images-test` 5,
   `dockerfile-pins-test` 5, `oci-cli-safe-workdir-test` 3,
   `oci-cli-git-version-test` 2, `git-helper-runtime-version-test` 1
   and `git-helper-image-integration-test` 1.
3. The project tests take 12.8 s (item 5) and 909 ms (item 2); each
   unit test takes 1 ms or less.
4. Seventeen mutants, each caught and restored: the git floor ignored;
   output naming no version accepted; the runtime's minimum version
   ignored; the runtime version check skipped; the capsule's uid
   allowed; a failed start not removed; a thrown start not removed; the
   network removed while a container stays; ipc shared with the host;
   the helper not recorded; the helper left after a failed acquire; the
   helper forgotten while its removal fails; that failure hidden; the
   floor at 2.53; the helper run with `--pid=host`; `--read-only`
   removed; the `:no-pull` flag spliced into the argv.
5. After item 5 no `mf-helper-it-` container or network was left.
6. clj-kondo: 0 errors, 0 warnings. stratum-lint passes.

## Deployment Plan

The first acquire of a capsule with a repository builds the helper
image from its Dockerfile, as for the task images.

## Related Issues/PRs

1. #3387, #3440, #3444, #3496: the credentialed command path this
   container is for.

## Checklist

1. [x] Apache header present on the new Clojure files and this doc.
2. [x] Results recorded above.
3. [x] stratum-lint passes on the changed files without warn mode.
