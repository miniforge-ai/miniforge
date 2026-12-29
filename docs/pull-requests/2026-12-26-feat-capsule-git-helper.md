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
   and the model gateway's (`images/buildable-images`), and the task
   image list
   (`images/task-runner-images`, which the executor's `:image-type`
   must name) leaves the helper out. `ensure-task-image!`, which an OCI
   acquire runs on its task image, refuses the helper's image by any tag
   or digest (`:sidecar-image`). The image carries the label
   `ai.miniforge.sidecar=git-helper`, and the acquire refuses an image
   with it as `:sidecar-image` under any name, before it reads the
   image's ENV. It reads the label in the
   `image inspect` that resolves the image's digest
   (`image/image-identity`), so an acquire makes as many runtime calls as
   before. The label's value is all the inspect printed after the id's
   line break, but for the one line break the CLI ends with, untrimmed.
2. It runs as uid and gid 10001, the image's `git-helper` account, not
   the capsule's 1000, on a network of its own
   (`network/create-network!`) whose bridge role, `h`, is not the model
   gateway's, with no mount and no namespace of another container. On Podman, an empty read-only tmpfs covers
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
   (`:git-helper/git-too-old`). A `git --version` stopped at its
   deadline fails as `:timeout`, and one that fails, exits other than 0
   or prints no version as `:git-helper/version-check-failed`, naming
   the exit and what it printed.
5. `start!` removes what it made once, out of reach of an interrupt,
   unless every step passed with no interrupt pending. A failure is
   returned, a throw rethrown, and an interrupt, one that came during
   the removal included, thrown as `InterruptedException`. A removal
   that does not finish is reported: in the failure's data as
   `:git-helper/removal`, naming the container, network and attempt, or
   suppressed on the launch's own exception (`cleanup/after-failure!`,
   which throws an Error or interrupt first). A throw that is neither,
   with an interrupt pending after the removal, is thrown as
   `InterruptedException` with that throw suppressed on it. An Error or
   an interrupt the removal throws after a returned failure, itself or
   as another exception's cause, ends the launch: that Error or
   interrupt is thrown, an interrupt with this thread's flag set
   (`cleanup/propagate!`). Any other throw of the removal is reported in
   the failure's data.
6. Before the helper starts, `launch!` builds its image when it is
   missing and resolves its digest within `:prepare-timeout-ms`, 120 s,
   or the time left before the deadline, whichever is less
   (`prepare-image!`), and throws `InterruptedException` when an
   interrupt is pending after the runtime check or that preparation. A
   deadline that has passed before the runtime check, or before the
   preparation, fails the launch as `:timeout` with nothing more run.
   The runtime check's `info` call waits the release default, 120 s, or
   the time left, whichever is less (`network/read-runtime-facts`), and
   one that bound stops fails the launch as `:timeout`. An
   interrupt of the launching thread while it waits for the preparation
   interrupts the inspect or build then running, and no build starts
   after an inspect that an interrupt ended (`image/ensure-image!`). The
   inspect that resolves the digest must find the label
   `ai.miniforge.sidecar` naming the image key, as the Dockerfile sets
   it, or the launch fails as `:git-helper/image-unmarked` before any
   network is made. The label is a marker: it refuses a tag on another
   image, such as a task image, and an acquire refuses an image that
   carries it as a task's; it does not show how a local image was
   built.
   `launch!` takes `deadline-ms`, the epoch millisecond the helper must
   stop by, or nil for none. `start!` reads the time left before it
   creates the network: with none left it returns `:timeout` and creates
   nothing. The create waits the release default or that time left,
   whichever is less, and a create that bound stops fails as `:timeout`;
   the attempt's removal still runs, since the runtime may have made
   the network. `start!` reads the time left again just before the run.
   With none left it returns
   `:timeout` naming the helper and removes the network; else the gate
   checks, and the run uses, the keep-alive command for that time. The
   run's timeout is `:start-timeout-ms` or the time left, whichever is
   less (`capped`), and a start that timeout stops fails as `:timeout`
   (`process/run-runtime-timed` marks its own timeout `:timed-out?`).
   No container starts while an interrupt is pending: the helper is
   removed and `InterruptedException` thrown.
   The git check and the helper `launch!` returns name the container by
   the full id `run -d` printed, as `:id`; a run that prints none fails
   as `:git-helper/start-failed`. The time left is read again once the container runs:
   with none left the start fails as `:timeout` and the helper is
   removed, and the git check's timeout is `:version-timeout-ms` or that
   time left. The keep-alive is relative, as the capsule's is (N11
   §2.2), so the helper can outlive the deadline by the time its start
   took.
7. Its settings are `config/dag-executor/runtime/git-helper.edn` over
   `git-helper-settings/default-settings`, checked against a malli
   schema. A setting that does not match fails `launch!` naming its
   key, and a uid equal to the capsule's is refused. Settings that are
   neither nothing nor a map (`Packaged`, `[:maybe map?]`) are refused
   before the merge, naming their type. `:image-key` must
   name an `images.edn` entry marked `:sidecar?`.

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
| `oci_cli/git_helper.clj` (new) | `helper-for`, `run-argv` (the runtime's `:no-pull` flag is one argument), `interrupted`, `version-refusal`, `gate-refusal`, `capped`, `now-ms`, `remove!`, `removal-problem`, `prepare-image!`, `start!`, `launch!`. Signature: `(launch! descriptor capsule-name attempt deadline-ms packaged)`, where `deadline-ms` is an epoch millisecond or nil, and `(start! descriptor settings helper digest deadline-ms)`. Both return the helper with its container's full `:id`. `network-role` is `h`. |
| `oci_cli/git_helper_settings.clj` (new) | `default-settings`, `Settings` (`:image-key` an enum of the `:sidecar?` keys of `images.edn`; `:cpus` above 0), `Packaged`, `settings`, `tmpfs-options`. |
| `config/dag-executor/runtime/git-helper.edn` (new) | The packaged settings, `:prepare-timeout-ms` among them. |
| `executor/docker/Dockerfile.git-helper` (new) | The helper image: Alpine 3.25 by index digest; git, openssh-client-default and ca-certificates at pinned versions; gh 2.107.0 from a build stage that installs curl 8.24.0-r0 and checks the tarball's sha256; the label `ai.miniforge.sidecar=git-helper`. |
| `runtime/images.edn` | The `:git-helper` entry, marked `:sidecar? true`; the comment says its Dockerfile's label names the entry's key. |
| `runtime/images.clj` | `buildable-images`, every entry but `:default` and `:gateway`; `task-runner-images` leaves out those and the entries marked `:sidecar?`. Stratum metadata, and the lookups read the catalog directly. |
| `oci_cli/image.clj`, `oci_cli.clj` | The catalog of images built here is `buildable-images`, renamed from `task-runner-images`; the build, the never-pull lookups and `ensure-all-images!` read it. New `sidecar-repository-image`; `ensure-task-image!` refuses a sidecar's image as `:sidecar-image`. `ensure-image!`'s `:unknown-image-key` carries a catalog message, with the key and the catalog's keys as data. New `image-identity`, `identity-inspect-format` (it names the inspect result's Go field `.ID` and reads the label inside `with .Labels`) and `sidecar-image-refusal`; `image-config-digest` is replaced by `image-identity`, and `resolve-image-digest!` is renamed `resolve-image!` and returns `{:digest :sidecar}`; the acquire refuses an image with the sidecar label, before it reads the image's ENV. `build-image!`'s `:build-failed` and `:dockerfile-not-found` carry catalog messages, their old maps as data. `image-identity` removes only the CLI's final line break and reads the label whole. `ensure-image!` starts no build while the thread has an interrupt pending, and returns `:interrupted`. |
| `oci_cli/process.clj` | `run-runtime-timed` adds `:timed-out? true` to the result of its own timeout. |
| `oci_cli/container.clj` | New `helper-attempt-label`; `remove-attempt-containers` takes a label, `attempt-label` by default. |
| `executor.clj` | `task-runner-images` is `images/task-runner-images`. Behavior change: `prepare-docker-executor!` refuses an `:image-type` outside that list as `:unknown-image-key`, also with a custom `:image` or `:ensure-image? false`, where it used to return an executor; the default `:minimal` is in the list. Its message is a catalog message naming the key and the task images. |
| `runtime/registry.edn` | Podman's `:private-pid` (`--pid=private`), `:no-implicit-tmpfs` (`--read-only-tmpfs=false`) and `:default-mounts-mask` (`--tmpfs /run/secrets:ro,nosuid,nodev,noexec,size=1k`) run options. |
| `oci_cli/git_version.clj` | The `:bundle-fsck` floor, 2.56, the image's git; `version` and `at-least?`; `below?` reads `version`. |
| `oci_cli/network.clj` | `create-network!` takes an optional timeout, the release default when not given, and reports a create that timeout stops as `:timeout`; new `read-runtime-facts` reads the facts within a given timeout and marks a read it stopped; `runtime-facts` reads them within the release default. |
| `oci_cli/launch.clj` | `keep-alive-command` is public: the helper stops by the deadline `launch!` is given. |
| `runtime/messages/en-US.edn` | Twenty-three messages: the helper's refusals, settings that are not a map, an interrupted launch, a removal that does not finish, the image preparation's timeout, a start past its bound, a run that printed no container id, a deadline passed before the start or before the git check, a git check stopped at its deadline or printing no version, an image without its label, an unknown image key, a sidecar's image used as a task's, a failed build or a missing Dockerfile, a build not started after an interrupt, a network create past its bound, and a runtime facts read past its bound. |
| `oci_cli_git_helper_test.clj` (new) | The helper's unit tests. |
| `git_helper_runtime_version_test.clj` (new, project) | The runtime qualification check against a stand-in CLI, which starts a process per call. |
| `git_helper_image_integration_test.clj` (new, project) | On a Podman qualified for the helper's network, the helper launched from the built image: its confinement, its mount table, its packages, its git refusing crafted bundles, and its removal. |
| `executor_image_type_test.clj` (new) | A sidecar's image is refused as a task's `:image-type`. |
| `images_test.clj`, `dockerfile_pins_test.clj`, `dockerfile_home_test.clj`, `oci_cli_image_test.clj`, `oci_cli_security_gate_test.clj` | The `:git-helper` entry, its Dockerfile, and the two catalogs; a sidecar's image refused as a task's; the unknown key's message. |
| `network_test.clj` | The create's and the facts read's timeouts. |
| `gateway_sidecar_test.clj` | A gateway network create its bound stops is `:timeout`, and the network is removed. |
| `oci_cli_test.clj` | `remove-attempt-containers` with a label; `run-runtime-timed`'s timeout marker; `image-identity`'s digest; `cancel-once-started` moves to `oci_cli_test_support.clj`, which the helper's preparation test uses too. |
| `session_mount_test.clj` | Stubs `resolve-image!`. |

### Known limits

1. On Podman the helper's network is created with the registry's
   `--opt isolate=strict` and `--interface-name`. `launch!` runs
   `network/check-isolated`, the check a capsule's isolated network
   runs, on `network/read-runtime-facts`: a runtime that does not match each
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
4. The helper image's label marks it as the helper's; it does not show
   how a local image was built. Before the helper runs any command with
   a credential, a later change runs the image id the helper's own build
   returns, as `gateway_image.clj` does for the model gateway's image.

### Size

The PR has 2196 reportable lines against main 7a99fb461e, over the 600
budget. It had 963 before the second review, which added 267, 1230
before the third, which added 353: 105 in source, 245 in tests and 3
in the Dockerfile, 1583 before the fourth, which added 94: 33 in
source and 61 in tests, 1677 before the fifth, which added 27: 29
in tests, less 2 in source, 1704 before the identity template's
fix, which added 12: 6 in source and 6 in tests, and 1716 before the
merge of main 30189e0da5, which took 14 away: main's own change to
`images.clj` now matches 15 of this PR's lines there, and
`images_test.clj` has one more. The sixth review added 49 to the 1702: 13 in
source and 36 in tests. The merge of main d60b2983fd, after which the
helper names its network's options, added 5: 4 in source and 1 in
tests. The seventh review added 186 to the 1756: 51 in source and 135
in tests. The eighth review added 196 to the 1942: 86 in source, 63 of
them in `network.clj`, which the PR had not changed before, and 110 in
tests. The ninth review added 36 to the 2138: 9 in source and 27 in
tests. The tenth review added 22 to the 2174: 3 in source and 19 in
tests. Of the third review's test lines, 129 are in
`oci_cli_test.clj` and `oci_cli_test_support.clj`, most of them a move:
the two `with-acquisition-timeout` tests go up to stratum 0 and
`cancel-once-started` to the support file, and each moved line counts
once removed and once added.

1. Source, 818: `git_helper.clj` 383, `image.clj` 145 (the catalog
   rename, the sidecar refusal and label, the build messages, and the
   build not started after an interrupt), `git_helper_settings.clj` 75,
   `network.clj` 63 (the create's and the facts read's timeouts; the
   count includes the lines of `create-network!` it re-indents),
   `git_version.clj` 39, `container.clj` 37, `oci_cli.clj` 24,
   `executor.clj` 19, `images.clj` 18, `process.clj` 13 and
   `launch.clj` 2.
2. Tests, 1321: `oci_cli_git_helper_test.clj` 710,
   `git_helper_image_integration_test.clj` 147, `oci_cli_test.clj` 124,
   `oci_cli_image_test.clj` 117, `git_helper_runtime_version_test.clj`
   55, `oci_cli_security_gate_test.clj` 53, `network_test.clj` 23, `gateway_sidecar_test.clj` 15,
   `executor_image_type_test.clj` 36, `oci_cli_test_support.clj` 20,
   `images_test.clj` 13, `dockerfile_pins_test.clj` 4,
   `dockerfile_home_test.clj` 2 and `session_mount_test.clj` 2.
3. `Dockerfile.git-helper`, 57.

The helper's launch and its image are one change: the integration test
launches the built image through `launch!` and removes it through
`remove!`, so neither is checked without the other.

MINIFORGE_PR_BUDGET_OVERRIDE: the helper and its image are one change; 1321 of the 2196 lines are tests.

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

### Third review

1. The helper image carries the label `ai.miniforge.sidecar=git-helper`,
   read in the digest inspect (`image-identity`); the acquire refuses an
   image with it, under any name, as `:sidecar-image`. Before and after,
   an acquire of a task image built here makes three runtime calls
   before the container is created: `image exists`, the digest inspect
   and the ENV inspect.
2. `build-image!`'s two errors carry catalog messages.
3. A launch throw that is neither an Error nor an interrupt, with an
   interrupt pending after the removal, is thrown as
   `InterruptedException`, with that throw suppressed on it.
4. `launch!` takes the deadline as an epoch millisecond, and `start!`
   reads the time left just before the run, so the time the image's
   preparation and the network took is not added to the helper's life.
5. `:image-key` must name a `:sidecar?` entry.
6. The preparation-timeout test cancels the preparation only once it has
   started (`cancel-once-started`).

### Fourth review

1. `prepare-image!` requires the local image's `ai.miniforge.sidecar`
   label to name the image key (`:git-helper/image-unmarked`), so a tag
   on another image is refused. The label is a marker, not a record of
   how the image was built (seventh review, item 1).
2. The run's timeout and the git check's are capped by the time left
   before the deadline, and the clock is read again once the container
   runs. `gate-refusal` makes no runtime call, so the time left is read
   after it, as before.
3. After a launch failure, a removal throw with an Error or an
   `InterruptedException` in its chain goes to `cleanup/propagate!`;
   `not-error?` had no other use and is removed.
4. Settings that are neither nothing nor a map are refused before the
   merge (`Packaged`).

### Fifth review

1. An interrupt of the launching thread while `prepare-image!` waits
   interrupts the inspect or build then running. `with-acquisition-timeout`
   cancels its body when its caller is interrupted (#3642, taken in by
   the merge of main cd8382c035), and throws the interrupt with the flag
   set, so `prepare-image!`'s own catch of the interrupt is removed.

### The identity template on Docker

CI's `executor-test` failed on 25d27452ce: every acquire of a
digest-pinned image was refused as having no local digest. The template
that reads an image's id and sidecar label named the JSON key `.Id`. The
Docker CLI runs an inspect template on its typed result first, whose Go
field is `ID`, and when that fails runs it on the inspect JSON with
missing keys as errors. The JSON of an image with no labels has no
`Labels` key, so the inspect failed. The template now names `.ID` and
reads the label inside `with .Labels`; Podman accepts both forms. No
test here runs Go templates on Docker: CI's `executor-test`, whose
`docker-executor-*` tests acquire a pinned image on Docker, covers it.

### Merge with main

The merge of main 05087880ab took main's cljfmt layout in the acquire
and in the `with-acquisition-timeout` tests, which this PR moves. A
later commit applies cljfmt to `git_helper.clj` and its test.

The merge of main 752119ad97 took in #3576, which lists a launch attempt's
containers by full id (`--no-trunc`). `remove-attempt-containers` keeps
its label arity and lists by full id with either label;
`oci-cli-test`'s label case expects that listing.

The merge of main cd8382c035 had no conflict. It took in #3642, by
which `with-acquisition-timeout` cancels its body when the calling
thread is interrupted while it waits.

The merge of main 30189e0da5 took in #3342, the model gateway
sidecar's image, which the executor builds itself and which
`task-runner-images` leaves out. `buildable-images`, which the catalog
build, `ensure-all-images!` and the never-pull lookups read, leaves it
out too, and `task-runner-images` leaves out `:default`, `:gateway`
and the entries marked `:sidecar?`. `images-test`'s task-runner test,
which main moved to stratum 1, keeps main's gateway assertions and
gains this PR's git-helper assertion and one that `buildable-images`
leaves out the gateway. The Dockerfile pin check reads the gateway's
Dockerfile with the catalog's. The commit after the merge, 51a85bb504,
says "marked `:sidecar?`" where this PR's comments and docstrings said
"a sidecar's": the gateway's image has no `:sidecar?` mark and no
`ai.miniforge.sidecar` label, and nothing here requires either of it.

The merge of main d1bab827c0 had no conflict. It took in #3624 and
the docstring #3657 gives `exec-in-container` in `container.clj`, a
file this PR also changes.

The merge of main d60b2983fd had no conflict. It took in #3348, the
model gateway sidecar's start and release, by which
`network/create-network!` takes the registry flag keys of the
network's options. The commit after the merge, 4fef362b78, has the
helper pass `network-create`, `[:isolated-network-create]`, the one key
the function used before, so the helper's network is created as it
was. The test stubs take the new argument, and the launch test checks
the keys the helper passes.

### Sixth review

1. `version-refusal` reports a `git --version` stopped at its deadline
   (`:timed-out?`) as `:timeout`, and an exec that fails, exits other
   than 0 or prints no version as `:git-helper/version-check-failed`,
   with the exit and what it printed or why the exec failed.
   `:git-helper/git-too-old` is for a version read below the floor.
2. After a returned failure, a removal that throws an exception whose
   cause is an Error or an `InterruptedException` ends the launch with
   that cause (`cleanup/fatal-cause`), as `cleanup/after-failure!` does
   for a throw, so the interrupt flag is set for an interrupt the
   removal wraps.
3. `:cpus` must be above 0: Docker reads 0 as no CPU limit.
4. The message for a deadline passed before the git check no longer
   says the helper was removed; a removal that does not finish is in
   `:git-helper/removal`.
5. The test of a start stopped by a throw checks that the interrupt
   flag is set after the rethrow, and clears it.
6. The runtime qualification test's qualified row expects the image's
   two inspections and `:git-helper/image-unmarked`, so a launch that
   stops after `info` with another error fails it.

### Seventh review

1. Thread 5083134227: no code change. The label stays a marker that
   keeps the helper image out of a task's acquire and refuses a tag on
   another image; the docstring of `prepare-image!` and this doc say so.
   Running the id of the helper's own build is a later change (Known
   limits, item 4).
2. Thread 5083134272: the git check and the returned helper use the full
   container id `run -d` printed (`gateway-sidecar/container-id-pattern`);
   a run that prints none fails as `:git-helper/start-failed`, and the
   removal still finds the helper by its attempt's label.
3. Thread 5083134306: the helper's bridge role is `h`; the model
   gateway's is `g`.
4. Thread 5083134325: `image/ensure-image!` starts no build while the
   thread has an interrupt pending, and returns `:interrupted`.
5. Thread 5083134362: `process/run-runtime-timed` adds `:timed-out? true`
   to the result of its own timeout, and `start!` reports that as
   `:timeout`; a runtime that exits 124 itself is still a start failure.
   Every other caller reads only `:exit`, `:out` and `:err`.
6. Thread 5083134396: `launch!` checks the deadline before the runtime
   check and again before the image's preparation, and caps the
   preparation's wait by the time left.
7. Thread 5083134446: `image-identity` reads the label whole, removing
   only the CLI's final line break, so the helper's check and a task's
   acquire both see a value with a line break before or after it.
8. Thread 5083134480: the built-image test runs only where the runtime
   is qualified for the helper's network (`network/check-isolated`).

### Eighth review

1. Thread 5084333351: the acquire refuses an image with the sidecar
   label as `:sidecar-image` without reading its ENV; the ENV of any
   other image is read as before.
2. Thread 5084333426: `start!` reads the time left before it creates the
   network, and the create waits the release default or that time left,
   whichever is less. `network/create-network!` takes the timeout as an
   optional argument; without it, as the model gateway calls it, the
   wait is the release default, as before. A create its bound stops is
   `:timeout`. Behavior change for the model gateway: a network create
   its 120 s bound stops now fails the gateway's start as `:timeout`,
   not `:egress/network-create-failed`; the start removes what it made
   either way, and nothing on that path reads the code.
3. Thread 5084333472: `start!` checks for a pending interrupt after the
   network is created and before the run, and starts no container while
   one is pending.
4. Thread 5084333522: `network/read-runtime-facts` reads the runtime's
   facts within a given timeout and marks a read that bound stopped;
   `network/runtime-facts`, which the model gateway calls, reads them
   within the release default, as before. `launch!` reads them within
   the release default or the time left, whichever is less, and a read
   its bound stops fails as `:timeout`, not as an unqualified runtime.
5. Thread 5084333614: the bundle script fails when a repository cannot
   be made or its refs read, and the rows check the fsck message ids
   git printed, `hasDotgit` and `missingEmail` (git 2.56.1, the image's),
   as well as the exit and the refs fetched.

### Ninth review

1. Thread 5085007919: `launch!` reads the time left once and uses that
   value for both the deadline check and the runtime facts read's bound,
   so the read never gets a bound of zero or less, which
   `run-runtime-timed` runs unbounded. Every other bound this PR derives
   from the time left (the network create, the run, the git check, the
   image's preparation) is checked and capped with the same value.
2. Thread 5085007984: a git check that passes but returns after the
   deadline, which the exec's host grace allows, is `:timeout`, and the
   helper is removed.
3. Thread 5085008057: when the deadline has passed before the network is
   created, `start!` returns `:timeout` without a removal, since nothing
   was made.
4. Thread 5085008124: no live Docker row; the Docker argv, the skipped
   `info` read and the label parsing have unit rows.

### Tenth review

1. Thread 5085640571: the catch around a failed launch's removal reads
   the throwable from slingshot's context, not its object, which is the
   data map when an ex-info is anywhere in the cause chain. A throw it
   does not turn into the pending interrupt is rethrown as it came, with
   slingshot's `throw+`.
2. Thread 5085640647: no change. An empty `ai.miniforge.sidecar` value
   names no image key: `launch!` refuses such an image as unmarked, and
   no Dockerfile here sets one.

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
   throws `InterruptedException`, as does a launch throw with an
   interrupt pending after the removal; the helper's keep-alive is the
   time left before the deadline when the run starts, and a deadline
   passed by then is `:timeout` with no run and the network removed; a
   task image's key as `:image-key` is refused before any runtime call;
   a removal that errs, leaves the container or throws is reported with
   the launch's failure, or suppressed on its exception, and an interrupt
   the removal throws after a failure is thrown with the flag set; an
   interrupt of the launching thread during the image's build interrupts
   the build and is thrown with the flag set, with no network or
   container made;
   settings that are not a map are refused naming their type; a helper
   image without its label, or with another value, is refused before
   any network; the run's and the git check's timeouts are capped by the
   time left, and a deadline passed while the container starts is
   `:timeout` with the helper removed and no git check, and its message
   does not say the helper was removed; a git check stopped at its
   deadline is `:timeout`, and one that fails or prints no version is
   `:git-helper/version-check-failed`; a removal's wrapped interrupt is
   thrown with the flag set; `:cpus` 0 is refused; a Podman fact
   the registry does not qualify is refused naming the fact, before any
   image, network or container; a helper whose container stays keeps
   its network; the helper's bridge role is not the gateway's, read
   from `gateway-topology/topology`; the git check and the returned
   helper use the full id `run -d` printed, and a run that prints none,
   or a short id, fails as `:git-helper/start-failed`; a start the
   runner's bound ended is `:timeout`, and a runtime that exits 124
   itself a start failure; a deadline passed before the runtime check,
   or one that passes before the image's preparation, is `:timeout`
   with no further runtime call, and a short remainder caps the
   preparation's wait; a preparation whose image check an interrupt
   ends builds nothing; a helper label with a line break before or
   after it is refused; a deadline passed before the network's create
   is `:timeout` with no create or run, the create's and the runtime
   check's waits are capped by the time left, with the release default
   when there is no deadline, and a create or runtime check its bound
   stops is `:timeout`, with the helper removed once after the create;
   an interrupt pending once the network exists starts no container,
   removes the helper and is thrown.
2. `git-helper-runtime-version-test` (new, project test): against a
   stand-in runtime CLI, Podman 5.7.2, Podman 5.8.3 run rootless, or
   `info` output it cannot read, is refused naming the fact before any
   network or container; the qualified facts pass the check to the
   image's two inspections, where the stand-in's image, which has no
   sidecar label, is refused as `:git-helper/image-unmarked`; Docker
   reads no facts.
3. `executor-image-type-test` (new): `prepare-docker-executor!` refuses
   `:image-type :git-helper` with a message naming the key and ensures
   no image; a task image's key is ensured. In `oci-cli-image-test`:
   `ensure-task-image!` refuses the helper's image by its tag, another
   tag and a digest, present or not, with no runtime call;
   `image-identity` reads the digest and the sidecar label; the
   identity template names `.ID` and reads the label inside
   `with .Labels`, and keeps a label with a line break before or after
   it, or a blank one, whole; an image check that an interrupt ends
   starts no build; a failed
   build and a missing Dockerfile carry their messages. In
   `oci-cli-security-gate-test`: an image with the sidecar label, under
   a name that is not a sidecar's, is refused as `:sidecar-image` with
   no container created, and so is a task image whose label has a line
   break before or after `git-helper`. In `oci-cli-test`:
   `run-runtime-timed` marks the result of its own timeout
   `:timed-out?`, and a command that exits 124 itself carries no
   marker.
4. The dag-executor namespaces this touches and their neighbours:
   `oci-cli-test`, `oci-cli-security-gate-test`, `interface-test`,
   `executor-test`, `oci-cli-image-test`, `registry-test`,
   `images-test`, `dockerfile-pins-test`, `dockerfile-home-test`,
   `session-mount-test`, `oci-cli.network-test` (the create's and the
   runtime check's bound, the release default without one, and a
   runtime that exits 124 itself still a create failure),
   `governed-default-image-test` (workflow), and
   `task-image-healthcheck-integration-test` (project).
5. `git-helper-image-integration-test` (new, project test), on a Podman
   that `network/check-isolated` qualifies for the helper's network,
   against the built image, which it never builds or pulls; elsewhere it
   skips: the image's
   inspect shows the sidecar label; `launch!` starts the helper, which
   runs as 10001:10001 with no capability, a read-only root, no ipc, a
   private pid namespace, no-new-privileges, no mount and only its own
   network (`podman inspect`); as the helper's user a write reaches /tmp
   and none of /, /etc, /run, /var/tmp, /dev and /dev/shm; its account is
   `git-helper` and `ssh -G -F /dev/null` runs; its git is 2.56.1 and gh
   runs; git, openssh-client-default and ca-certificates are installed
   and curl is not (`apk info`); its git, with `transfer.fsckObjects`,
   refuses a bundle with a tree entry named `.git` and one with a commit
   whose author has no email, printing the fsck message ids `hasDotgit`
   and `missingEmail` and fetching nothing, and fetches a plain one; the
   script that makes the bundles exits 0;
   its mount table (/proc/self/mountinfo) holds, outside /proc, /sys and
   /dev, exactly /, /etc/hostname, /etc/hosts, /etc/resolv.conf,
   /run/.containerenv, an empty /run/secrets and /tmp, and every other
   mount point is under /proc, /sys or /dev. Those three are checked only
   that far because the points the runtime mounts and masks there vary by
   host (an SELinux host has /sys/fs/selinux). Last, `remove!` returns
   `:released? true`.
6. Mutants, each run and restored in one JVM.
7. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.

### Results

On ef38252727, with the eighth review's fixes; the commit after it
changes only this doc:

1. Items 1 to 5, the two gateway namespaces, main's network, sidecar,
   dir-trust, topology and gate namespaces and their two integration
   tests, and `worktree-test`, on 2a4eb61686: 404 tests over 26
   namespaces, 2400 assertions, 0 failures, 0 errors. On ef38252727,
   `oci-cli.gateway-sidecar-test` and `oci-cli.network-test`: 38 tests,
   340 assertions, 0 failures. `oci-cli-git-helper-test` has 31,
   `oci-cli.network-test` 10, `oci-cli-security-gate-test` 39,
   `oci-cli-test` 81 and `oci-cli-image-test` 25.
2. Item 5 ran on Podman 5.8.3 against the same image, with the runtime
   qualified, and passed in 13.1 s; the bundle script exited 0, and
   git 2.56.1 printed `hasDotgit` and `missingEmail` for the two
   malformed bundles. `git-helper-runtime-version-test` took 1.1 s.
3. The new and changed unit tests take 0.9 ms or less, warm best of
   three, but the gateway's failed-start test, 88 ms with its new row;
   the stalled ENV inspect row returns before its stub's 2 s.
4. Ten mutants, each caught and restored: a timed-out create left
   unmarked fails the gateway's row, 2 failures; the ENV read before the
   sidecar refusal, 2 failures; no deadline check before the create, 1;
   the create's wait not capped, 3; a create its bound stopped not
   marked :timeout, 2; no interrupt check before the run, 1; the
   runtime check's wait not capped, 3; a runtime check its bound
   stopped read as facts, 2; `read-runtime-facts` ignoring its bound, 1;
   a failing step in the bundle script, 6.
5. clj-kondo: 0 errors, 0 warnings on the changed files; cljfmt and
   stratum-lint pass at each commit.

On 104ba1d6b0, with the seventh review's fixes; the commit after it
changes only this doc:

1. Items 1 to 5, the two gateway namespaces, main's network, sidecar,
   dir-trust, topology and gate namespaces and their two integration
   tests, and `worktree-test`: 400 tests over 26 namespaces, 2330
   assertions, 0 failures, 0 errors. `oci-cli-git-helper-test` has 29,
   `oci-cli-test` 81, `oci-cli-security-gate-test` 39 and
   `oci-cli-image-test` 25.
2. Item 5 ran on Podman 5.8.3 against the image
   `sha256:055532d5e3b92f602f46337f329cd3b6c638b9a3f1041e74b22b5669c182cfe1`,
   with the runtime qualified, and passed in 13.3 s; no `mf-helper-it-`
   container or network was left. `git-helper-runtime-version-test`
   took 1.1 s.
3. Of the new unit tests, warm best of three, the cancelled image
   check's takes 54 ms, with a 50 ms bound; the exit-124 row's 7 ms;
   the others 6 ms or less.
4. Twelve mutants, each caught and restored, run on the working tree
   these eight commits hold, before the exit-124 row became its own
   test: the helper's bridge role set to the gateway's, 1 failure; the
   git check by name, 1; a run printing no id accepted, 9 failures and
   3 errors; the helper returned without its id, 1; the runner's
   timeout read as a start failure, 2; the timeout left unmarked, 1;
   the deadline not checked before the runtime check, 4, or before the
   preparation, 2; the preparation's wait not capped, 1; a build after
   an interrupted check, 4; the label trimmed, 4; the label split by
   lines, 5.
5. clj-kondo: 0 errors, 0 warnings on the changed files; cljfmt and
   stratum-lint pass at each commit.

On e687d9fe02, with the sixth review's fixes; the commit after it
changes only this doc:

1. Items 1 to 5, with `oci-cli.gateway-image-test` and
   `oci-cli.gateway-test`: 297 tests, 1750 assertions, 0 failures, 0
   errors. The namespaces have the same test counts as on 9fc067ed89;
   the new cases are rows of existing tests. Item 5 passed in 12.9 s,
   and `git-helper-runtime-version-test` took 1.1 s.
2. Eighteen mutants, each caught and restored: the eleven of 9fc067ed89, with
   `removal-fatal-kept-as-data` now against the new form, and seven for
   this review: the message saying the helper was removed, 1 failure; a
   timed-out check read as a version, 2; a failed check reported as too
   old, 4; the removal's wrapper thrown in place of its interrupt, 3;
   `:cpus` 0 accepted, 2 failures and 2 errors; the rollback rethrowing
   without setting the flag, 8; a qualified runtime stopped after `info`
   with another error, 2.
3. clj-kondo: 0 errors, 0 warnings on the changed files. stratum-lint
   passes.

On 4fef362b78, the merge of main d60b2983fd and the fix after it:

1. Items 1 to 5, the two gateway namespaces above, and main's
   `oci-cli.network-test`, `oci-cli.gateway-sidecar-test`,
   `oci-cli.dir-trust-test`, `oci-cli.gateway-topology-test`,
   `oci-cli.gateway-gate-test`, `dir-trust-id-integration-test` and
   `network-in-use-integration-test`: 354 tests, 2167 assertions, 0
   failures, 0 errors. Item 5, which creates the helper's network on
   Podman, passed in 13.3 s. `network-in-use-integration-test` makes no
   assertion here, since `docker.io/library/alpine:3.19` is not local.
2. Nineteen mutants, each caught and restored: the eighteen above and
   the helper's network created with no options, 1 failure.
3. clj-kondo: 0 errors, 0 warnings on the changed files; before the
   fix it reported `create-network!` called with 4 arguments where it
   takes 5. cljfmt and stratum-lint pass.

On 7b0ac7c362, after the merge with main 05087880ab; the commit after
it changes only this doc:

1. Items 1 to 5: 257 tests over 16 namespaces, 1527 assertions, 0
   failures, 0 errors: `oci-cli-test` 80, `oci-cli-security-gate-test`
   38, `interface-test` 33, `executor-test` 26, `oci-cli-image-test` 23,
   `oci-cli-git-helper-test` 20, `registry-test` 12,
   `session-mount-test` 7, `images-test` 6, `dockerfile-pins-test` 5,
   `dockerfile-home-test` 2, and one each in `executor-image-type-test`,
   `governed-default-image-test`, `git-helper-runtime-version-test`,
   `git-helper-image-integration-test` and
   `task-image-healthcheck-integration-test`.
2. Item 5 ran on Podman 5.8.3, linux/arm64, against the image built from
   this Dockerfile with `podman build --pull=never`,
   `sha256:055532d5e3b92f602f46337f329cd3b6c638b9a3f1041e74b22b5669c182cfe1`,
   67,155,552 bytes, labelled `ai.miniforge.sidecar=git-helper`. It
   passed in 13.8 s, and no `mf-helper-it-` container or network was
   left.
3. `git-helper-runtime-version-test` takes 1.2 s. Of the new unit tests,
   the preparation bound's takes 54 ms, with a 50 ms bound; the others
   take 2 ms or less.
4. 42 mutants, each caught and restored. The 8 of the third review: the
   acquire ignoring the sidecar label; `image-identity` not reading the
   label; a failed build without its message; a launch throw with an
   interrupt pending not thrown as the interrupt; a passed deadline
   starting the helper; the run given the epoch deadline as its time;
   any `:image-key` accepted; and, against item 5, the label left out
   of the inspect format. The 15 of the first review: the helper kept
   in the task image list; the helper dropped from the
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
   the argv, and `remove!` reporting `:released? false`. The 34 ran on
   b2e643e179.
5. clj-kondo: 0 errors, 0 warnings. stratum-lint passes.

On 8e8ec18602, with the fourth review's four fixes:

1. Items 1 to 5: 261 tests over the same 16 namespaces, 1551
   assertions, 0 failures, 0 errors; `oci-cli-git-helper-test` has 24,
   and the other counts are as above.
2. Item 5 passed in 12.8 s against the same image, and
   `git-helper-runtime-version-test` took 1.1 s. The four new unit tests
   take under 1 ms.
3. Six mutants, each caught and restored: settings of any type
   accepted, 1 failure and 2 errors; a removal's Error or interrupt
   kept as data, 6 failures; the image's label not checked, 6; the
   run's timeout not capped, 1; the git check's timeout not capped, 1;
   the clock not read after the run, 2 failures and 1 error.
4. clj-kondo: 0 errors, 0 warnings on the changed files at each of the
   four commits. stratum-lint passes.

On 70bab68de0, after the merge with main cd8382c035, with the fifth
review's fix; the commit after it changes only this doc:

1. Items 1 to 5: 262 tests over the same 16 namespaces, 1558
   assertions, 0 failures, 0 errors; `oci-cli-git-helper-test` has 25,
   and the other counts are as above.
2. Item 5 passed in 12.8 s against the same image, and
   `git-helper-runtime-version-test` took 1.2 s. The new unit test takes
   under 1 ms.
3. Seven mutants, each caught and restored: the six above, with the
   same counts, and the cancel on a caller's interrupt skipped in
   `with-acquisition-timeout`, 1 failure.
4. clj-kondo: 0 errors, 0 warnings on the changed files. stratum-lint
   passes.

On 9fc067ed89, after the merges of main 30189e0da5 and d1bab827c0; the
commit after it changes only this doc:

1. Items 1 to 5, with `oci-cli.gateway-image-test` (18) and
   `oci-cli.gateway-test` (16) from main: 297 tests, 1728 assertions, 0
   failures, 0 errors. The 16 namespaces have the same 263 tests as on
   8e32967353. Item 5 passed in 12.7 s.
2. Eleven mutants, each caught and restored: the nine below, with the
   same counts, and two for the merge: `buildable-images` keeping
   `:gateway`, 1 failure; `task-runner-images` keeping it, 2 failures.

On 8e32967353, with the identity template's fix:

1. Items 1 to 5: 263 tests over the same 16 namespaces, 1561
   assertions, 0 failures, 0 errors; `oci-cli-image-test` has 24, and
   the other counts are as above. Item 5 passed in 14.2 s.
2. `executor-test`'s `docker-executor-*` tests need Docker, which this
   host does not run, so they did not run here; CI runs them.
3. On Podman 5.8.3 the template prints the helper image's id and
   `git-helper`, and alpine's id and an empty line.
4. Nine mutants, each caught and restored: the seven above, with the
   same counts; the template naming `.Id`, 2 failures; the label read
   without `with .Labels`, 1 failure.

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

On the working tree of the ninth review's head: 13 namespaces (the
git helper, gateway, network, image, security gate and oci-cli tests,
the runtime version test and the built-image test), 263 tests, 1837
assertions, 0 failures. Three mutants, each caught and restored: the facts read's
bound read from the clock again, 2 failures; no deadline check after a
passing git check, 2 failures and 1 error; a removal after a create that
was never attempted, 1 failure.

On the working tree of the tenth review's head: the same 13 namespaces,
264 tests, 1852 assertions, 0 failures, and the three mutants above
caught again. A mutant that passes slingshot's object, not the
throwable, to the interrupt check was caught, 4 failures in
`test-a-launch-throw-carrying-data-is-rethrown-whole`. One that
rethrows with `throw` in place of slingshot's `throw+` survived: inside
that catch both rethrow the same throwable. The catch uses `throw+`.

## Deployment Plan

None: nothing calls `launch!` yet. When a later change does, `launch!`
builds the helper image from its Dockerfile when it is missing, as for
the task images, and never pulls it.

## Related Issues/PRs

1. #3387, #3440, #3444, #3496: the credentialed command path this
   container is for.
2. #3642: `with-acquisition-timeout` cancels its body when its caller is
   interrupted, which `prepare-image!` relies on.

## Checklist

1. [x] Apache header present on the new Clojure files and this doc.
2. [x] Results recorded above.
3. [x] stratum-lint passes on the changed files without warn mode.
