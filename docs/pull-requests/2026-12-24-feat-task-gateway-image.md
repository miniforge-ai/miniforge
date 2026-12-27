<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(dag-executor): model gateway sidecar image

## Overview

Adds `Dockerfile.task-gateway` and the `:gateway` entry in `runtime/images.edn`
(`docker.io/miniforge/task-gateway:latest`), the image the per-capsule model gateway sidecar runs from
(N11-delta-2 §5.8.4). It is the pinned `eclipse-temurin:21-jdk` base plus babashka 1.13.231, checked against
the release's published sha256, and nothing else. The gateway program is not in the image: the executor
mounts its source files read-only.

## Motivation

The aarch64 "static" babashka build is linked against glibc, so it does not run on the alpine task images.
The operator chose a dedicated image on the glibc base the clojure task image already pins, so every governed
capsule's sidecar runs from one image whatever image the capsule uses.

## Changes in Detail

1. `executor/docker/Dockerfile.task-gateway`: the base by digest, bb's version and both architecture sums as
   ARGs (the same values as `Dockerfile.task-runner-clojure`), one RUN that picks the sum by architecture,
   downloads, checks, and unpacks bb. `USER 1000:1000`; with no command the image prints its bb version.
2. `runtime/images.edn`: the `:gateway` entry, so `ensure-image!` builds it from the bundled Dockerfile and the
   pinning checks read it. Every entry but `:default` is a task image to `oci-cli/image` (#3326), so the gateway
   image's repository is never pulled by any reference, as a task image's is not.
3. `dockerfile_pins_test`: the catalog now has three bundled Dockerfiles, and a new test checks that every
   Dockerfile that installs bb pins one version and one pair of sums.
4. `images_test`: the `:gateway` Dockerfile lookup. The pre-commit stratum autofix also labeled this file's
   definitions by layer, moved the two tests that use `fully-qualified-image-pattern` into a Layer 1 section, and
   dropped the blank line after the license header; no test body changed. A new assertion checks that
   `:gateway` is among the task-runner images, so main's never-pull tests (`oci-cli-image-test`) cover its
   repository.
5. N11-delta-2 Annex A: the model gateway bullet records the gateway image in `images.edn`, now that the spec is
   on main (#3315).

## Testing Plan

1. `dockerfile_pins_test`, `images_test` and `oci-cli-image-test` on the JVM, after merging main.
2. Built by hand with Podman 5.8 on arm64: the sum check printed `OK`, `bb --version` printed
   `babashka v1.13.231`, and the image ran read-only with all capabilities dropped, no new privileges and no
   network, as uid 1000. Image size 610 MB, of which the base is 516 MB.

## Deployment Plan

`ensure-image!` builds the image on first use, as it does the task images. Nothing launches it until the
sidecar PR.

## Related Issues/PRs

1. #3315, the N11-delta-2 §5.8 spec, merged.
2. #3326, which never pulls a task image's repository.
3. The model-gateway component, backends and isolated-network PRs.

## Checklist

- [x] Fully qualified image reference
- [x] Base by digest, bb by version and published sha256
- [x] One bb version across images, checked by a test
- [ ] Every Copilot finding fixed or answered
