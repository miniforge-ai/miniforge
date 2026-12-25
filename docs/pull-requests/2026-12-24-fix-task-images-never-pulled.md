<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(dag-executor): task images are built locally and never pulled

## Overview

The task images that `runtime/images.edn` names are built on the host from their bundled Dockerfiles. They must never
be pulled. The OCI-CLI executor now never pulls one, and the capsule's `run` never pulls any image:

1. `resolve-image-digest!` pulls a missing image only when its reference is pinned by digest (`@sha256:`) and is not a
   task image.
2. `acquire-environment!` builds a missing task image with `ensure-task-image!`. A failed build ends the acquire with
   `:image-not-built` and a catalog message that says the image must be built locally. Nothing falls back to a pull.
3. The capsule's `run` argv carries the runtime's `:no-pull` flag (`--pull=never`), declared in `runtime/registry.edn`.

## Motivation

Task images are built locally and must never be pulled. Before this change two paths could pull one:

1. `acquire-environment!` built a missing task image but ignored the build's result. When the build failed,
   `resolve-image-digest!` found the image missing and pulled it by its tag.
2. `docker run` and `podman run` pull a missing image by default (`--pull=missing`).

## Changes in Detail

1. `oci_cli/image.clj`:
   1. `digest-pinned?` (layer 0): true for a reference ending in `@sha256:<64 hex>`.
   2. `task-image-key` (layer 1): the images.edn key of a task image, or nil. It reads every entry but `:default`, so
      a task image added to images.edn later is covered without a code change.
   3. `resolve-image-digest!` (layer 2): pulls only a missing, digest-pinned reference that is not a task image. A
      task image pinned by digest in images.edn is still never pulled.
   4. `ensure-task-image!` (layer 2): builds a missing task image from its bundled Dockerfile, and returns
      `:image-not-built` when the build fails, with the build's error as `:cause`. A present image, or one that is
      not a task image, is ok.
   5. `pull-image!` stays: the digest-pinned path above still uses it. Its docstring says when it is called.
2. `oci_cli.clj`: `acquire-environment!` runs the security gate only after `ensure-task-image!` is ok. This replaces
   the inline lookup and the ignored `ensure-image!` call. The namespace no longer refers `image-exists?`.
3. `oci_cli/container.clj`: `create-container` puts `(registry/flag kind :no-pull)` after `run -d`.
4. `runtime/registry.edn`: `:no-pull "--pull=never"` under the `:flags` of `:docker`, `:podman` and `:nerdctl`, and a
   line for it in the header. The spelling was checked against `podman run --help` (Podman 5.8.2), `docker run
   --help` (Docker client 29.4.0) and nerdctl's command reference, which all document `--pull=never`. There is no
   branch on `:runtime/kind`.
5. `runtime/messages/en-US.edn`: `:oci/image-not-built`, and `:oci/image-not-local` for the refusal below.
6. `oci_cli/launch.clj`: when no digest resolves, `security-gate-check` refuses with `:oci/image-not-local`. It says
   the image is not local, that an image given by tag is never pulled, and to pull it first or give it by digest. The
   refusal was "Execution plan violates a hard-stop capsule-isolation policy". The code
   (`:security-policy-violation`) and the findings are unchanged.
7. Tests:
   1. `oci_cli_image_test`: no task image missing locally is pulled; a task image pinned by digest is not pulled; a
      missing digest-pinned remote image is pulled and a missing tag reference is not; `digest-pinned?`;
      `ensure-task-image!` builds a missing task image, skips a present one and leaves other images alone, without
      a pull; a failed build gives `:image-not-built` with the catalog message; `acquire-environment!` on a task
      image whose build fails returns `:image-not-built` and creates no container. The runtime CLI is stubbed by
      one `runtime-stub` that models a local image store. These replace
      `resolve-image-digest-pulls-only-a-missing-image-test`.
   2. `oci_cli_test`: `create-container-never-pulls-test`: the run argv of every runtime in the registry starts
      `run -d --pull=never`.
   3. `oci_cli_security_gate_test`: the nil-digest refusal carries the `:oci/image-not-local` text, which names the
      image and says how to get it.
   4. `registry_test`: every runtime declares `:no-pull` in its own `:flags`, not by fallback to Docker's. The
      fallback test's comment no longer says `:nerdctl` has empty `:flags`.
8. `projects/miniforge/test/.../executor_test.clj` (its own commit, first): the Docker lifecycle tests that acquire a
   capsule used `alpine:latest`. With tags no longer pulled they would skip as "Docker not available" on a runner
   that lacks the image. They now acquire from Alpine pinned by digest, the base `Dockerfile.task-runner` pins, which
   is still pulled. `docker-available?` takes the image as an argument so the file keeps its three layers. The tests
   that only construct an executor keep the tag.

### Behavior change for remote images given by tag

A missing image whose reference is a tag, such as images.edn's `:default` (`docker.io/library/alpine:latest`) or an
executor `:image` given by tag, is no longer pulled. The security gate then stops the launch, since no digest
resolves for it, with the `:oci/image-not-local` message. Pull such an image first, or reference it by digest.
Governed runs use the clojure task image unless an executor config names another image, so they are not affected.

`projects/miniforge/e2e/.../sandbox_e2e_test.clj` acquires `alpine:latest` in two tests, so they now need that image
present locally. The e2e suite runs by hand, not in CI. It is not changed here: the file has no layer markers, and
staging it makes the pre-commit stratum autofix relabel the whole file.

## Testing Plan

1. JVM, with the runtime CLI stubbed: `oci-cli-image-test`, `registry-test`, `oci-cli-test`,
   `oci-cli-security-gate-test`, `session-mount-test`, the component's `executor-test` and `images-test`: 164 tests,
   638 assertions, no failure. Each new test takes under 4 ms.
2. The project's `executor-test` under `:integration`, as CI's integration job runs it. Its Docker tests skip on a
   host with no Docker daemon, so CI is where they run.
3. stratum-lint check, then `--fix` on a copy: no finding, and `--fix` changes nothing. clj-kondo: no error or
   warning. The pre-commit hooks of both commits passed.
4. By hand on Podman 5.8.2: `run --pull=never` starts a local image given as `sha256:<id>`, and for a missing image
   it exits 125 with `image not known`, without a pull.
5. On Podman 5.8.2, through the real executor: a capsule acquired from the digest-pinned Alpine and one from the
   local `task-runner` image each ran a command and were released. Both runs passed `run -d --pull=never`.

## Deployment Plan

No configuration change. Operators should know of one behavior change:

1. A capsule image that is not a task image, configured by tag and not present locally, was pulled before. It is
   not pulled now, and the acquire is refused with a message that names the image and says to pull it first or give
   it by digest (`<repo>@sha256:<digest>`). An image given by digest is still pulled when missing.
2. Task images are built from their bundled Dockerfiles when missing, as before. A failed build now ends the acquire
   with `:image-not-built` instead of falling back to a pull.

## Related Issues/PRs

1. #3316 also edits `runtime/registry.edn` (Podman's `:flags`). Whichever merges second has a one-line conflict.
2. #3318 adds the `:gateway` image to images.edn. `task-image-key` covers it with no change here.

## Checklist

- [x] No task image is pulled, by digest resolution or by `run`
- [x] The no-pull flag is registry data for each runtime, with no branch on `:runtime/kind`
- [x] A failed task-image build is a typed error with catalog text
- [x] Image names unchanged
- [ ] Every Copilot finding fixed or answered
