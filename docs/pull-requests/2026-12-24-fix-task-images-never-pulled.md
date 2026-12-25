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
   1. `pullable-reference?` (layer 1), the only way to a pull: true for a plain, fully qualified
      `host[:port]/path@sha256:<64 hex>`. The host has a dot or a port, or is `localhost`. A port has no leading
      zero, since a client reads `0443` as `443`, so each port has one spelling. Each path component is
      lower-case. A transport prefix (`docker://`, `containers-storage:`), a short name, a tag beside the digest
      or anything after it does not match, so it is never pulled. This is an allowlist: a pull happens only for
      the one form it names, rather than for everything a list of known cases fails to catch.
      `qualified-tag-reference?` (layer 1) is the same name with an optional tag and no digest. Both build their
      regex from `qualified-name-pattern` (layer 0).
   2. `task-image-key` (layer 1): the images.edn key of a task image, or nil. It reads every entry but `:default`, so
      a task image added to images.edn later is covered without a code change.
   3. `image-repository` (layer 0): the repository a reference names, without its tag or digest, in one spelling.
      A colon before the last slash is a registry port, as in `localhost:5000/x:tag`. The host is lower-cased in
      the root locale (`Locale/ROOT`, as `push_auth.clj` does) and the path kept. Docker Hub is `docker.io` under
      any of its host names (`index.docker.io`, `registry-1.docker.io`, `registry.hub.docker.com`), with or
      without `:443`, and for a short name, and a one-part path there is under `library/`. It decides which
      repository a reference names, never whether it is pulled. `task-repository-image` (layer 1) gives the
      catalog reference of the task image whose repository a reference names, by any tag or digest, or nil.
   4. `resolve-image-digest!` (layer 2): pulls only a missing reference that `pullable-reference?` accepts and
      whose repository is not a task image's. A digest reference to a task image's repository is never pulled,
      though images.edn lists that repository by tag. Build selection (`task-image-key`) and the digest lookup
      still use the exact reference.
   5. `ensure-task-image!` (layer 2): builds a missing task image from its bundled Dockerfile, and returns
      `:image-not-built` when the build fails, with the build's error as `:cause`. A present image, or one that is
      not a task image, is ok.
   6. `build-by-digest-refusal` (layer 0): a build names the image it makes by tag (`build -t`), so
      `ensure-task-image!` and `ensure-image!` refuse an images.edn entry with a Dockerfile that is given by digest,
      as `:image-ref-not-buildable`, without running a build. No entry is given by digest today.
   7. `pull-image!` stays: the digest-pinned path above still uses it. Its docstring says when it is called.
2. `oci_cli.clj`: `acquire-environment!` runs the security gate only after `ensure-task-image!` is ok. This replaces
   the inline lookup and the ignored `ensure-image!` call. The namespace no longer refers `image-exists?`.
3. `oci_cli/container.clj`: `create-container` puts `(registry/flag kind :no-pull)` after `run -d`.
4. `runtime/registry.edn`: `:no-pull "--pull=never"` under the `:flags` of `:docker`, `:podman` and `:nerdctl`, and a
   line for it in the header. The spelling was checked against `podman run --help` (Podman 5.8.2), `docker run
   --help` (Docker client 29.4.0) and nerdctl's command reference, which all document `--pull=never`. There is no
   branch on `:runtime/kind`.
5. `runtime/messages/en-US.edn`: `:oci/image-not-built`, `:oci/buildable-image-pinned`, and the five refusals
   below.
6. `oci_cli/launch.clj`: when no digest resolves, `security-gate-check` refuses with a message that says what to do.
   The refusal was "Execution plan violates a hard-stop capsule-isolation policy". The code
   (`:security-policy-violation`) and the findings are unchanged.
   1. A task image's catalog reference (`task-image-key`): `:oci/task-image-not-local`. Task images are built
      locally and never pulled, so the operator should rebuild it and check that the runtime can inspect it.
   2. Another tag or a digest in a task image's repository (`task-repository-image`):
      `:oci/task-repository-ref-not-local`. It is never pulled, and a rebuild makes only the catalog reference, so
      the operator should use that reference, which the message names, or make this exact reference local.
   3. Another plain, fully qualified digest reference, whose pull or inspect failed: `:oci/pinned-image-not-local`.
      The operator should check that the digest exists in that registry and that the host can reach the registry
      and pull from it.
   4. A plain, fully qualified tag reference: `:oci/image-not-local`. An image given by tag is never pulled, so the
      operator should pull it first or give it by digest.
   5. Any other reference, such as one with a transport prefix, a short name or a tag beside a digest:
      `:oci/image-ref-not-plain`. It is never pulled, so the operator should give it in one of the two plain forms
      or pull it by hand, which makes that exact reference local. This covers forms the allowlist leaves out on
      purpose, such as a bracketed IPv6 registry host.
7. `runtime/images.edn`: `:default`, the image a launch that names no `:image` uses, is
   `docker.io/library/alpine@sha256:deacde40…`, the multi-arch index of Alpine 3.25, the newest stable branch, in
   support until 2028-11-01. The index has `linux/amd64` and `linux/arm64` entries, read with `podman manifest
   inspect`. The Docker tests use the same digest. It was `docker.io/library/alpine:latest`, which is no longer
   pulled, so a default launch on a host without it would be refused. Pinned by digest, it is pulled when missing.
   Nothing else reads the old string: the Kubernetes executor has its own default in `kubernetes-defaults.edn`, and
   the governed default is a task image.
8. Tests:
   1. `oci_cli_image_test`, with the runtime CLI stubbed by one `runtime-stub` that models a local image store:
      1. No task image missing locally is pulled, nor one pinned by digest in images.edn, nor a digest reference to
         a task image's repository under each Docker Hub host name, with and without `:443`, or with an upper-case
         host, including under a Turkish default locale.
      2. Of missing references, only a plain, fully qualified digest outside the task repositories is pulled
         (`ghcr.io/...@sha256`, `localhost:5000/...@sha256`). A transport prefix, a short name, a tag beside the
         digest, anything after it, an upper-case path, or a port with a leading zero (`docker.io:0443`,
         `registry-1.docker.io:00443` against each task repository, `ghcr.io:0443`) is not. A missing tag
         reference is not pulled, and a local image is not pulled again.
      3. `pullable-reference?`, `qualified-tag-reference?`, `image-repository` and `task-repository-image` on
         those forms.
      4. Every images.edn entry with a `:dockerfile` is given by tag. `ensure-task-image!` and `ensure-image!`
         refuse a buildable entry given by digest as `:image-ref-not-buildable`, with no runtime call.
      5. `ensure-task-image!` builds a missing task image, skips a present one and leaves other images alone,
         without a pull. A failed build gives `:image-not-built` with the catalog message, and
         `acquire-environment!` on a task image whose build fails returns it and creates no container.
      6. These replace `resolve-image-digest-pulls-only-a-missing-image-test`.
   2. `oci_cli_test`: `create-container-never-pulls-test`: the run argv of every runtime in the registry starts
      `run -d --pull=never`.
   3. `oci_cli_security_gate_test`: the nil-digest refusal carries each of the five messages for its case: a
      qualified tag reference, a qualified digest reference, a task image's catalog reference, another tag or
      digest in a task repository (naming the catalog reference), and a reference with a transport prefix, a short
      name or a tag beside a digest. Only the first and the last say the operator may pull it by hand.
   4. `registry_test`: every runtime declares `:no-pull` in its own `:flags`, not by fallback to Docker's. The
      fallback test's comment no longer says `:nerdctl` has empty `:flags`.
9. `projects/miniforge/test/.../executor_test.clj`: the Docker lifecycle tests that acquire a capsule used
   `alpine:latest`. `docker-executor-lifecycle-test` now acquires from images.edn's `:default`, so CI fails if that
   digest can no longer be pulled. The rest acquire from a fixed copy of the same digest, `test-image`, so a change
   to `:default` does not change what they check. `docker-available?`
   used to acquire and release a capsule, so a failed acquisition on a host with Docker read as "Docker not
   available" and skipped. It now checks only that the daemon answers, and an acquisition failure fails the test.
   The env-vars, workdir, resource-limits, invalid-command and copy-nonexistent tests asserted only inside their
   `with-environment` callback, so a failed acquisition asserted nothing. Each callback now returns `(result/ok {})`
   and the test asserts that `with-environment` is ok. The other tests there already assert on the acquire or on
   the callback's result. The tests that only construct an executor keep the tag.

### Behavior change for remote images given by tag

A missing image whose reference is a tag, such as an executor `:image` given by tag, is no longer pulled. The
security gate then stops the launch, since no digest resolves for it, with the `:oci/image-not-local` message. Pull
such an image first, or reference it by digest.
Governed runs use the clojure task image unless an executor config names another image, so they are not affected.

`projects/miniforge/e2e/.../sandbox_e2e_test.clj` acquires `alpine:latest` in two tests, so they now need that image
present locally. The e2e suite runs by hand, not in CI. It is not changed here: the file has no layer markers, and
staging it makes the pre-commit stratum autofix relabel the whole file.

## Testing Plan

1. JVM, with the runtime CLI stubbed: every test namespace of the dag-executor component (48 namespaces): 628
   tests, 3169 assertions, no failure. Each new test takes under 4 ms.
2. The project's `executor-test` under `:integration`, as CI's integration job runs it: 20 tests, 22 assertions, no
   failure. Its Docker tests skip on a host with no Docker daemon, so CI is where they run. CI's Test job runs on
   `ubuntu-latest`, which has Docker: in main's last green run this namespace printed only "SKIPPED: Kubernetes not
   available", so its Docker tests ran. The pinned Alpine 3.25 digest is a multi-arch index with a `linux/amd64`
   entry.
3. stratum-lint check, then `--fix` on a copy: no finding, and `--fix` changes nothing. clj-kondo: no error or
   warning. The pre-commit hooks of both commits passed.
4. By hand on Podman 5.8.2: `run --pull=never` starts a local image given as `sha256:<id>`, and for a missing image
   it exits 125 with `image not known`, without a pull.
5. On Podman 5.8.2, through the real executor: a capsule acquired from the digest-pinned Alpine and one from the
   local `task-runner` image each ran a command and were released. Both runs passed `run -d --pull=never`.

## Deployment Plan

No configuration change by operators. They should know of these behavior changes:

1. A capsule image that is not a task image, configured by tag and not present locally, was pulled before. It is
   not pulled now, and the acquire is refused with a message that names the image and says to pull it first or give
   it by digest (`<repo>@sha256:<digest>`). An image given as a plain, fully qualified digest reference is still
   pulled when missing. When that pull fails, the refusal says to check the digest and registry access. Any other
   form, such as a short name, a transport prefix, a tag beside a digest or a bracketed IPv6 registry host, is never
   pulled, and the refusal says to give it in a plain form or pull it by hand.
2. Task images are built from their bundled Dockerfiles when missing, as before. A failed build now ends the acquire
   with `:image-not-built` instead of falling back to a pull. No reference to a task image's repository is pulled,
   by tag or by digest. An images.edn entry with a Dockerfile must name its image by tag; one given by digest is
   refused as `:image-ref-not-buildable`.
3. A launch that names no `:image` now runs Alpine 3.25 pinned by digest, pulled when missing, instead of
   `alpine:latest`.

### Known Limits

1. A registry that mirrors Docker Hub, named as the host of a digest reference or set as a mirror in the runtime's
   registries configuration, can still serve a pull of a non-task repository. Such a pull is content-addressed, so
   it gets exactly the image the digest names. Only the operator's own configuration can name such a mirror.
2. An acquisition still runs whatever image is present under a task image's name, whether it was built here or
   pulled by something else. The stacked follow-up builds each task image once per process and runs it by the id of
   that build.

## Related Issues/PRs

1. #3316 also edits `runtime/registry.edn` (Podman's `:flags`). Whichever merges second has a one-line conflict.
2. #3318 adds the `:gateway` image to images.edn. `task-image-key` covers it with no change here.

## Checklist

- [x] No task image is pulled, by digest resolution or by `run`
- [x] The no-pull flag is registry data for each runtime, with no branch on `:runtime/kind`
- [x] A failed task-image build is a typed error with catalog text
- [x] Image names unchanged
- [ ] Every Copilot finding fixed or answered
