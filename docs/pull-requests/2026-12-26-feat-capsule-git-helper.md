<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(dag-executor): a git helper container, its image, and its launch and removal

## Overview

The git helper is a second container meant to run next to an OCI
capsule that has a repository. Later changes run the git and gh
commands that use the repository credential in it. This change adds its
image, its settings, and `git-helper/launch!` and `git-helper/remove!`,
with their tests. Nothing calls them yet: acquire and release are
unchanged, and the first change that runs a command in the helper wires
it into them.

1. The helper runs from its own image, the `:git-helper` entry of
   `images.edn`, built from `Dockerfile.git-helper` and never pulled:
   Alpine 3.25 by its index digest, with git 2.56.1-r0,
   openssh-client-default 10.6_p2-r0 and ca-certificates 20261020-r0,
   each version pinned, and gh 2.107.0, checked by sha256. curl, which
   fetches gh, is installed only in the build stage and is not in the
   image. The entry is marked `:sidecar? true`: the build, the
   never-pull lookups and the pin checks read every entry but `:default`
   (`images/buildable-images`), and the task image list
   (`images/task-runner-images`, which the executor's `:image-type`
   must name) leaves the helper out. `ensure-task-image!`, which an OCI
   acquire runs on its task image, refuses the helper's image by any tag
   or digest (`:sidecar-image`).
2. It runs as uid and gid 10001, the image's `git-helper` account, not
   the capsule's 1000, on a network of its own
   (`network/create-network!`), with no mount and no namespace of
   another container. On Podman, an empty read-only tmpfs covers
   /run/secrets, where the default line of Podman's mounts.conf mounts a
   host directory (the registry's `:default-mounts-mask`). It has no ipc namespace or /dev/shm
   (`--ipc=none`), a pid namespace of its own (`--pid=private` on
   Podman, whose `containers.conf` can default it to the host's), and a
   read-only root with no tmpfs the runtime adds (`--read-only-tmpfs=false`
   on Podman), so a `noexec` /tmp is its only writable path. It runs
   with `--cap-drop=ALL` and no-new-privileges, each proxy variable set
   empty, and memory, CPU and process limits of its own.
3. It carries the capsule's launch-attempt label and its own,
   `container/helper-attempt-label`, with the same attempt. `remove!`
   removes the containers with its own label, never the capsule, then
   its network.
4. Its git must be 2.56 or later (`git-version/floors` :bundle-fsck),
   the git its image pins, or `launch!` removes the helper and fails
   (`:git-helper/git-too-old`).
5. `start!` removes what it made once, out of reach of an interrupt,
   unless every step passed with no interrupt pending. A failure is
   returned, a throw rethrown, and an interrupt, one that came during
   the removal included, thrown as `InterruptedException`. A removal
   that does not finish is reported: in the failure's data as
   `:git-helper/removal`, naming the container, network and attempt, or
   suppressed on the launch's own exception (`cleanup/after-failure!`,
   which throws an Error or interrupt first). An Error the removal
   throws after a returned failure ends the launch.
6. Before the helper starts, `launch!` builds its image when it is
   missing and resolves its digest within `:prepare-timeout-ms`, 120 s
   (`prepare-image!`), and throws `InterruptedException` when an
   interrupt is pending after the runtime check or that preparation.
7. Its settings are `config/dag-executor/runtime/git-helper.edn` over
   `git-helper-settings/default-settings`, checked against a malli
   schema. A setting that does not match fails `launch!` naming its
   key, and a uid equal to the capsule's is refused.

## Motivation

Later changes move commits between the capsule and the helper as git
bundles. A bundle's objects are checked on fetch only from git
2.53 here: on git 2.43.7 a fetch from a bundle holding a tree entry
named `.git`, or a commit whose author has no email, succeeded with
`transfer.fsckObjects` and `fetch.fsckObjects` set; 2.53.0 and 2.54.0
refused both, and so does the image's 2.56.1. The floor is the image's
version, so a helper running an older git is refused.

## Changes in Detail

| File | Change |
|------|--------|
| `oci_cli/git_helper.clj` (new) | `helper-for`, `run-argv` (the runtime's `:no-pull` flag is one argument), `interrupted`, `not-error?`, `version-refusal`, `gate-refusal`, `remove!`, `removal-problem`, `prepare-image!`, `start!`, `launch!`. |
| `oci_cli/git_helper_settings.clj` (new) | `default-settings`, `Settings`, `settings`, `tmpfs-options`. |
| `config/dag-executor/runtime/git-helper.edn` (new) | The packaged settings, `:prepare-timeout-ms` among them. |
| `executor/docker/Dockerfile.git-helper` (new) | The helper image: Alpine 3.25 by index digest; git, openssh-client-default and ca-certificates at pinned versions; gh 2.107.0 from a build stage that installs curl 8.24.0-r0 and checks the tarball's sha256. |
| `runtime/images.edn` | The `:git-helper` entry, marked `:sidecar? true`. |
| `runtime/images.clj` | `buildable-images`, every entry but `:default`; `task-runner-images` leaves out the sidecars. Stratum metadata, and the lookups read the catalog directly. |
| `oci_cli/image.clj`, `oci_cli.clj` | The catalog of images built here is `buildable-images`, renamed from `task-runner-images`; the build, the never-pull lookups and `ensure-all-images!` read it. New `sidecar-repository-image`; `ensure-task-image!` refuses a sidecar's image as `:sidecar-image`. `ensure-image!`'s `:unknown-image-key` carries a catalog message, with the key and the catalog's keys as data. |
| `oci_cli/container.clj` | New `helper-attempt-label`; `remove-attempt-containers` takes a label, `attempt-label` by default. |
| `executor.clj` | `task-runner-images` is `images/task-runner-images`. Behavior change: `prepare-docker-executor!` refuses an `:image-type` outside that list as `:unknown-image-key`, also with a custom `:image` or `:ensure-image? false`, where it used to return an executor; the default `:minimal` is in the list. Its message is a catalog message naming the key and the task images. |
| `runtime/registry.edn` | Podman's `:private-pid` (`--pid=private`), `:no-implicit-tmpfs` (`--read-only-tmpfs=false`) and `:default-mounts-mask` (`--tmpfs /run/secrets:ro,nosuid,nodev,noexec,size=1k`) run options. |
| `oci_cli/git_version.clj` | The `:bundle-fsck` floor, 2.56, the image's git; `version` and `at-least?`; `below?` reads `version`. |
| `oci_cli/launch.clj` | `keep-alive-command` is public: the helper stops by the capsule's time limit. |
| `runtime/messages/en-US.edn` | Ten messages: the helper's refusals, an interrupted launch, a removal that does not finish, the image preparation's timeout, an unknown image key, and a sidecar's image used as a task's. |
| `oci_cli_git_helper_test.clj` (new) | The helper's unit tests. |
| `git_helper_runtime_version_test.clj` (new, project) | The runtime qualification check against a stand-in CLI, which starts a process per call. |
| `git_helper_image_integration_test.clj` (new, project) | On Podman, the helper launched from the built image: its confinement, its mount table, its packages, its git refusing crafted bundles, and its removal. |
| `executor_image_type_test.clj` (new) | A sidecar's image is refused as a task's `:image-type`. |
| `images_test.clj`, `dockerfile_pins_test.clj`, `dockerfile_home_test.clj`, `oci_cli_image_test.clj`, `oci_cli_security_gate_test.clj` | The `:git-helper` entry, its Dockerfile, and the two catalogs; a sidecar's image refused as a task's; the unknown key's message. |
| `oci_cli_test.clj` | `remove-attempt-containers` with a label. |

### Known limits

1. On Podman the helper's network is created with the registry's
   `--opt isolate=strict` and `--interface-name`. `launch!` runs
   `network/check-isolated`, the check a capsule's isolated network
   runs, on `network/runtime-facts`: a runtime that does not match each
   fact of the registry's `:isolated-network-qualified`, or whose
   `info` it cannot read, is refused with
   `:egress/runtime-unqualified` naming the fact, before anything is
   created. Docker gets a network with no options.
2. The helper's /tmp is 768 MiB and its memory limit 1024 MiB, since
   tmpfs pages count toward the limit. A full-history bundle of this
   repository's main branch measures 34.4 MiB (36,077,452 bytes); the
   bundle cap the transfer adds is 256 MiB, and /tmp holds the bundle
   and the pack fetched from it.
3. Nothing launches the helper yet, and the Kubernetes executor has
   none.

### Size

The PR has 1230 reportable lines against main 752119ad97, over the 600
budget. It had 963 before the second review, which added 267: 121 in
source and 146 in tests.

1. Source, 525: `git_helper.clj` 264, `git_helper_settings.clj` 63,
   `image.clj` 59 (the catalog rename and the sidecar refusal),
   `git_version.clj` 39, `container.clj` 37, `images.clj` 33,
   `executor.clj` 19, `oci_cli.clj` 9 and `launch.clj` 2.
2. Tests, 651: `oci_cli_git_helper_test.clj` 346,
   `git_helper_image_integration_test.clj` 131,
   `git_helper_runtime_version_test.clj` 55, `oci_cli_image_test.clj`
   54, `executor_image_type_test.clj` 36, `images_test.clj` 12,
   `oci_cli_test.clj` 7, `dockerfile_pins_test.clj` 4,
   `oci_cli_security_gate_test.clj` 4 and `dockerfile_home_test.clj` 2.
3. `Dockerfile.git-helper`, 54.

The helper's launch and its image are one change: the integration test
launches the built image through `launch!` and removes it through
`remove!`, so neither is checked without the other.

MINIFORGE_PR_BUDGET_OVERRIDE: the helper and its image are one change; 651 of the 1230 lines are tests.

### First review

1. The `:git-helper` entry is marked `:sidecar? true`, and the task
   image list leaves it out, so the task image health-check test no
   longer reads the helper's Dockerfile as a task image's. The executor
   refuses a sidecar's key as `:image-type`.
2. The image adds group and user `git-helper`, 10001, so OpenSSH's
   client, which needs a passwd entry, runs as the helper's user. A
   unit test ties the account to the settings' uid and gid.
3. On Podman the helper runs with `--pid=private`.
4. The helper runs with `--ipc=none` in place of `--ipc=private`, and on
   Podman with `--read-only-tmpfs=false`.
5. `launch!` checks every qualified runtime fact, not only the version.
   `network-refusal` and `:git-helper/runtime-too-old` are removed.
6. An interrupt during the launch, which a runtime command answers with
   exit 130, is thrown as `InterruptedException` after the removal, not
   read as a git older than the floor.
7. `start!` removes what it made once, outside its catch, and reports a
   removal that does not finish; the launch's own exception is kept.

### Second review

1. On Podman the helper runs with an empty read-only tmpfs on
   /run/secrets, where the default line of Podman's mounts.conf mounts
   a host directory that `podman inspect`'s `.Mounts` does not list. The
   live test reads the helper's /proc/self/mountinfo.
2. The helper carries `container/helper-attempt-label`, and `remove!`
   removes by it, so a helper rollback leaves the capsule alone.
3. Each proxy variable is set empty in the helper's run argv.
4. `ensure-task-image!` refuses a sidecar's image, by any tag or digest.
5. `start!` throws `InterruptedException` for an interrupt that came
   during the removal of a failed launch.
6. A removal that throws goes through `cleanup/after-failure!`, and an
   Error it throws after a returned failure ends the launch.
7. The image's preparation is bounded by `:prepare-timeout-ms`.
8. An interrupt pending after the runtime check or the image's
   preparation is thrown as `InterruptedException`.
9. The live test asserts that `remove!` returns `:released? true`.
10. `:unknown-image-key` carries a catalog message in its message slot,
    in `ensure-image!` and `prepare-docker-executor!`.

### Merge with main

The merge of main 752119ad97 took in #3576, which lists a launch attempt's
containers by full id (`--no-trunc`). `remove-attempt-containers` keeps
its label arity and lists by full id with either label;
`oci-cli-test`'s label case expects that listing.

## Testing Plan

Run with a temporary `MINIFORGE_HOME` and a CI-like git config
(`GIT_CONFIG_NOSYSTEM=1`, `GIT_CONFIG_GLOBAL=/dev/null`).

1. `oci-cli-git-helper-test` (new): the packaged settings are valid and
   name a uid that is not the capsule's; a bad setting is refused naming
   its key; the image's `git-helper` account has the settings' uid and
   gid; the run argv on Podman and Docker is all strings, passes
   `--pull=never` as one argument, joins only the helper's network as
   uid 10001 with `--ipc=none`, the registry's pid and tmpfs options and
   no mount; the git floor; the gate refuses an image not pinned by
   digest; a launch starts the helper and checks its git; a failed
   launch removes what it made, and so does a start stopped by a throw,
   which is rethrown; the argv carries both labels, each proxy variable
   empty, and on Podman the /run/secrets mask; `remove!` removes by the
   helper's label; an interrupt during the removal of a failed launch,
   or after the runtime check or the image's preparation, is thrown; an
   Error the removal throws ends the launch, with a launch's throw
   suppressed on it; a preparation past `:prepare-timeout-ms` fails as
   `:timeout` naming the image and is interrupted; an interrupt during
   the launch, or one pending after it, removes the helper once and
   throws `InterruptedException`;
   a removal that errs, leaves the container or throws is reported with
   the launch's failure, or suppressed on its exception; a Podman fact
   the registry does not qualify is refused naming the fact, before any
   image, network or container; a helper whose container stays keeps
   its network.
2. `git-helper-runtime-version-test` (new, project test): against a
   stand-in runtime CLI, Podman 5.7.2, Podman 5.8.3 run rootless, or
   `info` output it cannot read, is refused naming the fact before any
   network or container; the qualified facts pass the check; Docker
   reads no facts.
3. `executor-image-type-test` (new): `prepare-docker-executor!` refuses
   `:image-type :git-helper` with a message naming the key and ensures
   no image; a task image's key is ensured. In `oci-cli-image-test`:
   `ensure-task-image!` refuses the helper's image by its tag, another
   tag and a digest, present or not, with no runtime call.
4. The dag-executor namespaces this touches and their neighbours:
   `oci-cli-test`, `oci-cli-security-gate-test`, `interface-test`,
   `executor-test`, `oci-cli-image-test`, `registry-test`,
   `images-test`, `dockerfile-pins-test`, `dockerfile-home-test`,
   `governed-default-image-test` (workflow), and
   `task-image-healthcheck-integration-test` (project).
5. `git-helper-image-integration-test` (new, project test), on Podman
   against the built image, which it never builds or pulls: `launch!`
   starts the helper, which runs as 10001:10001 with no capability, a
   read-only root, no ipc, a private pid namespace, no-new-privileges,
   no mount and only its own network (`podman inspect`); as the
   helper's user a write reaches /tmp and none of /, /etc, /run,
   /var/tmp, /dev and /dev/shm; its account is `git-helper` and
   `ssh -G -F /dev/null` runs; its git is 2.56.1 and gh runs; git,
   openssh-client-default and ca-certificates are installed and curl is
   not (`apk info`); its git, with `transfer.fsckObjects`, refuses a
   bundle with a tree entry named `.git` and one with a commit whose
   author has no email, fetching nothing, and fetches a plain one; its
   mount table (/proc/self/mountinfo) holds, outside /proc, /sys and
   /dev, exactly /, /etc/hostname, /etc/hosts, /etc/resolv.conf,
   /run/.containerenv, an empty /run/secrets and /tmp, and every other
   mount point is under /proc, /sys or /dev. Those three are checked
   only that far because the points the runtime mounts and masks there
   vary by host (an SELinux host has /sys/fs/selinux). Last, `remove!`
   returns `:released? true`.
6. Mutants, each run and restored in one JVM.
7. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.

### Results

On this head, b2e643e179 (the merge with main 752119ad97):

1. Items 1 to 5: 246 tests over 15 namespaces, 1423 assertions, 0
   failures, 0 errors: `oci-cli-test` 80, `oci-cli-security-gate-test`
   37, `interface-test` 33, `executor-test` 26, `oci-cli-image-test` 22,
   `oci-cli-git-helper-test` 18, `registry-test` 12, `images-test` 6,
   `dockerfile-pins-test` 5, `dockerfile-home-test` 2, and one each in
   `executor-image-type-test`, `governed-default-image-test`,
   `git-helper-runtime-version-test`, `git-helper-image-integration-test`
   and `task-image-healthcheck-integration-test`.
2. Item 5 ran on Podman 5.8.3, linux/arm64, against the image built from
   this Dockerfile with `podman build --pull=never`,
   `sha256:91efba677a6c3e5a6ec34f4afd9d9dd54df3f131808ac088b04849d000bcd740`,
   67,155,322 bytes. It passed in 15.1 s, and no `mf-helper-it-`
   container or network was left.
3. `git-helper-runtime-version-test` takes 1.1 s. Of the new unit tests,
   the preparation bound's takes 60 ms, with a 50 ms bound; the others
   take 1 ms or less.
4. 34 mutants, each caught and restored. The 15 of the first review:
   the helper kept in the task image list; the helper dropped from the
   images built here; any `:image-type` accepted; the Dockerfile's uid
   not the settings'; the Podman pid option dropped; `--ipc=private`
   back; the Podman tmpfs option dropped; the qualification check
   skipped; a pending interrupt not checked; a removal that does not
   finish never reported, or a finished one always reported; the
   removal's throw rethrown in place of the launch's; the removal's
   failure not suppressed; the failure's removal data dropped; the
   removal run twice. The 17 of the second review: the helper's label
   dropped; `remove!` removing by the attempt label; the label arity
   ignoring its label; the proxy blanks dropped; the /run/secrets mask
   dropped from the argv, or from the registry; the interrupt during a
   failed launch's removal not checked; an Error the removal throws
   caught, or swallowed after a throw; the runtime check's or the
   preparation's pending interrupt not thrown; the preparation unbounded;
   its timeout's message not naming the image; a sidecar's image
   accepted as a task's; the sidecar check comparing whole references;
   the executor's or `ensure-image!`'s `:unknown-image-key` message a
   map. Two against item 5 on the built image: the mask dropped from
   the argv, and `remove!` reporting `:released? false`.
5. clj-kondo: 0 errors, 0 warnings. stratum-lint passes.

On the first pushed head, a8fc8ffb72, the image was built with
`podman build --pull=never` on Podman 5.8.3, linux/arm64. Its ID was
`sha256:d83f249f1e52065490f0e940d257cdf388fd14369d3c63744fc0f65d41fef710`,
67,146,986 bytes. The build's sha256 check of the gh tarball passed, and
the final stage installed 19 packages, 26.2 MiB. In the image git was
2.56.1, gh 2.107.0 and ssh OpenSSH_10.6p2, and curl was not installed.
The built-image test passed there in 14.5 s, after a first run that
found `run-argv` splicing the `:no-pull` flag into the argv as
characters; `run-argv` passes it as one argument. After it no
`mf-helper-it-` container or network was left.

## Deployment Plan

None: nothing calls `launch!` yet. When a later change does, `launch!`
builds the helper image from its Dockerfile when it is missing, as for
the task images, and never pulls it.

## Related Issues/PRs

1. #3387, #3440, #3444, #3496: the credentialed command path this
   container is for.

## Checklist

1. [x] Apache header present on the new Clojure files and this doc.
2. [x] Results recorded above.
3. [x] stratum-lint passes on the changed files without warn mode.
