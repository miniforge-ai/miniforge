<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(dag-executor): run each task image from this process's own build

## Overview

Task images are built locally from their bundled Dockerfiles and must never be pulled. #3326 stops miniforge from
pulling them, but it still runs whatever image is present under a task image's name, and that image may have come
from a registry. Now the first time a process acquires a capsule from a task image, it builds that image from its
bundled Dockerfile, even when an image is present under the name. The capsule runs by the id that build made, with
`--pull=never`, and the security gate checks that same id.

This PR was stacked on #3326, which merged as 19c1089aa. Its base is now main.

## Motivation

An image's name proves nothing: an image pulled under a task image's name is local, and so is one built from an
older Dockerfile. Running by name accepts either, and leaves a window between the check and the run in which the
name can be re-tagged. This applies to task images the rule N11-delta-2 §8.3 sets for the gateway sidecar image
(test obligation TO 42): run only an image id that the executor's own build of the bundled context produced, keyed
by the sha256 of that context, kept per process, and never an image found by name. The spec lands in #3315.

A record of built images keyed by name was the alternative. It would accept a stale image after a Dockerfile
change unless it were also keyed by the context's hash. It adds persistent state with concurrent writers, and
running by name would still leave the re-tag window. Building once per process keeps no state across processes,
and an upgrade with a changed Dockerfile builds the new image.

## Changes in Detail

1. `oci_cli/image.clj`:
   1. `build-image!` passes `--iidfile <temp file>` and returns the id the build wrote as `:image-id`. A build that
      exits 0 but reports no id is `:build-failed`. The temp file is removed. `--iidfile` is spelled the same in
      `podman build --help` (Podman 5.8.2), `docker build --help` (Docker client 29.4.0) and nerdctl's command
      reference, so it is not a registry flag. The id it writes is the one the runtime's `.Id` reports, which the
      gate inspects: Podman writes the image id, and buildx writes the config digest, or the manifest digest when
      Docker uses the containerd image store, which resolves images by that digest (`prefer-image-digest` in
      buildx's `build/opt.go`).
   2. `build-context` and `context-sha256` (layer 0): the context `build-image!` sends, read into memory, and its
      sha256 over each file under the Dockerfile's directory by relative path and content. A Dockerfile inside a
      JAR is a context of that one file, as `find-dockerfile-path` extracts it.
   3. `built-task-images` (layer 0): a per-process atom from `[descriptor image-key context-sha256]` to the id
      built.
   4. `ensure-task-image!` builds a task image once per process for each runtime and context, and returns
      `{:image <built id>}`. A later call reuses the id while the runtime still has that image, and builds again
      if it is gone. A failed build is `:image-not-built`, as before. A task image given by digest is still
      refused unbuilt, and an image that is not a task image is returned as given.
   5. `image-id?` (layer 0): true for `sha256:<64 hex>`.
   6. After the review of 5e651c50b:
      1. `build-image!` reads the `--iidfile` only after the build exits 0 and the file exists. Docker Buildx
         removes the file before it builds, so a failed build left none. The read then threw, and the acquire
         failed as `:acquire-failed` with a temp file name instead of `:image-not-built` with the build's error.
      2. `task-image-key` compares a tag reference by repository (`image-repository`) and tag (`image-tag`, new in
         layer 0, `latest` when none). So `docker.io/miniforge/task-runner`, `miniforge/task-runner` and
         `index.docker.io/miniforge/task-runner:latest` are the catalog's `docker.io/miniforge/task-runner:latest`.
         Each is built, never run from an image present under that name. A digest reference still matches only as
         written, and the build tags the catalog reference, not the spelling given.
      3. `run-once-per-key!` (layer 0) runs `ensure-task-image!`'s check and build for one key at a time. Callers
         that overlap it wait for its result instead of building again. A failed result is not kept, so the next
         call builds again. When the running caller's thread is interrupted, as an acquisition timeout does, or
         its run throws, a waiter runs the check and build itself. The run removes its entry, only if the entry is
         still its own, before it tells its waiters the run was abandoned, so a waiter that tries again never finds
         that entry and does not loop on it.
      4. After the review of 5cf0c47b5: `ensure-task-image!` reads the context once, hashes it for the key, and
         builds from a copy of it in a new temp directory (`write-context!`), removed after the build
         (`delete-context!`). Before, the build reread the bundled directory, so a file that changed between the
         hash and the build, for example while a caller waited on another's build, gave an id kept under the
         hash of a context it was not built from. A failed build's `:image-not-built` data names the bundled
         Dockerfile as `:dockerfile`; its `:cause` names the copy's path, which is gone by then.
      5. After the review of 0e5407a11: `build-image!` puts its `--iidfile` in a new temp directory of its own,
         which `Files/createTempDirectory` makes for this user alone, and removes the file and the directory after
         the build. Docker Buildx removes the file before it builds and writes it again by name later, so a file in
         the shared temp directory could be replaced in between. The build-context copy is made the same way.
      6. After the review of 15132a407: `ensure-task-image!` refuses a task image whose bundled Dockerfile is
         missing when it reads the context. The result is `:image-not-built` with cause `:dockerfile-not-found`, and
         no build runs and no id is kept. Before, the key's hash was nil and the build read the bundled path itself.
         A Dockerfile that appeared between the read and the build was built, and its id kept under the nil hash.
         A later ensure with the Dockerfile missing again found that id and ran it. Every build now runs from the
         copy its key was hashed from. `image-not-built` (layer 0) makes the error for a missing Dockerfile and for
         a failed build. With no race the outcome is unchanged: a missing Dockerfile was already `:image-not-built`
         with the same message. Only its `:cause` changes shape. It was `build-image!`'s error,
         `{:code :dockerfile-not-found :message {:path …}}`, with the path map as the message. It is now
         `{:code :dockerfile-not-found :data {:path …}}`.
2. `oci_cli.clj`: `acquire-environment!` gives the security gate the image `ensure-task-image!` returned. The gate
   resolves that id's digest, and the capsule is created from that digest, as before.
3. `oci_cli/launch.clj`: a no-digest refusal for an image id uses `:oci/image-id-not-local`, which says an image id
   is never pulled and a task image is built again on the next acquire. It does not say to pull.
4. `runtime/messages/en-US.edn`: `:oci/image-id-not-local`; `:oci/image-not-built` no longer says the image was
   missing, since a present image is built too.
5. Tests:
   1. `oci_cli_image_test`:
      1. The stub runtime writes an id to the build's `--iidfile`.
      2. With an image present under its name or not, a task image is built once, and the result is the built id,
         not the present image's id. A second ensure reuses it with no build, and nothing is pulled.
      3. Another context hash or another runtime builds again, and so does a built image that is gone.
      4. `build-image!` passes `--iidfile`, returns the id and removes the file, and a build with no id fails. The
         file's directory is not the shared temp directory, has mode `rwx------`, and is removed.
      5. `context-sha256` of `build-context` changes when any file in the directory changes; there is no context
         without a Dockerfile.
      6. `acquire-environment!` on a task image present under its name runs the capsule from the id this process
         built.
      7. Every test that ensures a task image binds its own `built-task-images`.
      8. A failed build that removes its `--iidfile` is `:build-failed`, and `ensure-task-image!` returns
         `:image-not-built` carrying the build's error.
      9. Other spellings of a task image build the catalog reference and run the built id. Another tag, a
         `localhost/` name and a digest reference are not task images.
      10. An ensure that overlaps a build of the same task image takes that build's id, and one build runs.
      11. `run-once-per-key!`: a waiter on a run whose thread was interrupted runs its own.
      12. `run-once-per-key!`: when the run a waiter waits on throws, the throw stays with its caller, `f` runs twice
          in all, and the in-flight map changes 5 times. The test holds the leader's removal for 20 ms, so with
          the old order (tell, then remove) the waiter's retries would each count.
      13. A Dockerfile that changes after its key was hashed: the build sends the content that was hashed, its
          copy is removed, and the next ensure builds the new content.
      14. A Dockerfile missing when the context is read, which appears before a build would run, is
          `:image-not-built` with no build and no id kept; missing again later, the same.
   2. `oci_cli_security_gate_test`: the image-id refusal carries `:oci/image-id-not-local`.

## Testing Plan

1. JVM, with the runtime CLI stubbed: every test namespace of the dag-executor component (48 namespaces): 637
   tests, 3222 assertions, no failure. Of the six tests added after the review, five take under 14 ms each,
   warm, and the one that holds a removal for 20 ms takes 29 to 42 ms. Building from the live directory, as before the
   snapshot, fails the snapshot test: the first build sends the changed file. With the old order in `run-once-per-key!`
   (tell the
   waiters, then remove the entry) that test fails: the in-flight map changed 56179 times instead of 5.
2. On Podman 5.8.2, through the real executor in one process, with both runtime entry points (`run-runtime` and
   `run-runtime-process`) recording each `build`, `pull` and `run`: two acquisitions from the local `task-runner`.
   Both were ok, in 1383 ms and 1193 ms on a loaded host, and each ran `echo` in its capsule. One build and no pull
   ran, so the second acquisition reused the first one's id. Both run argvs began `run -d --pull=never` and named
   the built id, `sha256:ff7eb324…`, which is also the local tag's id.
3. Cached builds, measured before this change on Podman 5.8.2 with `--pull=never --network=none --iidfile` and no
   tag change, while the host ran four other JVM jobs: `task-runner` 1.75 s and 1.20 s, `task-runner-clojure`
   2.57 s and 1.38 s. Each `--iidfile` held the id of the existing local tag.
4. Build cache, on Podman 5.8.2 (server 5.8.3), from local images only: an image that was saved, removed with its
   intermediates and loaded again, as a pull would leave it, was not used as a cache source by a build of the same
   Dockerfile, with one RUN step or two (0 "Using cache" lines, a new id). A control build with its intermediates
   kept hit the cache. On Docker, the legacy builder's local cache skips images not built locally, and BuildKit
   uses an image as cache only through `--cache-from`, which `build-image!` does not pass. The ids and sources are
   in the PR's comments.
5. stratum-lint check, then `--fix` on a copy: no finding, and `--fix` changes nothing. clj-kondo: no error or
   warning.
6. After the review of 15132a407: every dag-executor test namespace (48): 638 tests, 3234 assertions, no failure.
   The new test takes 2.9 ms, warm. With 15132a407's `image.clj` the new test fails 8 assertions: both ensures
   return the image built under the nil hash, a build ran, and the id was kept. With the refusal removed and the
   snapshot always written, the new test errors in `write-context!` on the nil context.

## Deployment Plan

No configuration change. Operators should know of these behavior changes:

1. The first acquisition of each task image in a process runs a build. With the layers cached it takes about 1 to
   3 s on Podman.
2. A host whose image under a task image's name was not built here now builds the image in full on first use. So
   does a host with an image built from an older Dockerfile. The build runs inside the acquisition timeout
   (`:acquisition-timeout-ms`, default 120 s), as the build of a missing task image already did.
3. A pulled image under a task image's name is no longer run. It stays on the host, untouched.

### Known Limits

1. Every run with a real runtime in the Testing Plan used Podman 5.8.x. Nothing here was run on Docker, nerdctl,
   BuildKit on containerd, or another Podman version. For those, the build with `--iidfile`, the id the build
   writes, the inspect of that id, the run by id, and whether a build takes a pulled image as cache were checked
   against their `--help` output, docs and source only.
2. The copy a build runs from keeps each file's contents, not its file mode, and the hash covers contents only.
   Today's contexts hold only the two Dockerfiles, which no `COPY` reads, so this changes no image. A context
   that later adds an executable file for `COPY` would need its mode kept and hashed. A Dockerfile read from a
   JAR already lost its mode when `find-dockerfile-path` extracted it.

## Related Issues/PRs

1. #3326, merged as 19c1089aa: task images are never pulled, and the run passes `--pull=never`. This PR was stacked
   on it. Main was merged in afterwards, and this PR's own diff did not change.
2. #3315 adds N11-delta-2, whose §8.3 provenance rule and TO 42 this applies to task images.
3. #3332 changes the same acquire site in `oci_cli.clj`: it resolves the image digest before the capsule's clock
   starts, and passes `(constantly digest)` to the gate. Whichever of the two merges second merges main and keeps
   both: build, take the built id, then read the clock.

## Checklist

- [x] A task image is built once per process and runs by the id its build made
- [x] The gate checks the same id the capsule runs
- [x] A build that fails, or reports no id, is an error; nothing falls back to a pull
- [x] Another build context builds again
- [ ] Every Copilot finding fixed or answered
