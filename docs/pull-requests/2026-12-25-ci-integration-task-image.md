<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# ci: build the minimal task image so the capsule integration tests run

## Overview

CI's `test` job now builds the `:minimal` task image before the project integration tests, so the tests that run
capsules under Podman in that image run in CI instead of printing `SKIP`.

## Motivation

`capsule_git_workdir_test`, `capsule_session_mount_test` and `kubernetes_pod_images_test` (under
`projects/miniforge/integration/ai/miniforge/dag_executor/`) run a capsule under Podman. Each skips when Podman or
the task image is absent, and none of them pulls or builds an image. The runner image ships Podman but not the
task image, so in CI all three have only printed `SKIP`. They have run only on machines that built the image by
hand.

## Changes in Detail

1. `.github/workflows/ci.yml`, `test` job: a step before "Project integration tests" builds the `:minimal` image
   of `runtime/images.edn`, named and located by that file: `docker.io/miniforge/task-runner:latest` from
   `executor/docker/Dockerfile.task-runner`, with the Dockerfile's directory as the build context. That is the
   command the executor's `build-image!` runs. The Dockerfile's base is alpine:3.19 pinned by digest. Its Claude
   Code and Codex downloads are pinned by version and sha256.
2. The step runs unless the job was cancelled, as the integration step does, and a failed build fails the job.
   Its output goes to `task-image-build.log`, which the job's log artifact now includes.
3. Two cases of `kubernetes_pod_images_test` still skip, since their images are neither built nor pulled here: its
   `:clojure` image case, and its init-container case, which uses the Kubernetes default image
   (`docker.io/library/alpine:latest`, `kubernetes-defaults.edn`).

## Testing Plan

1. The workflow parses as YAML, and the step's `bb -e` gives `docker.io/miniforge/task-runner:latest` and an
   existing Dockerfile path.
2. This PR's own CI run is the first Linux run of these three tests. Its `integration-output.log` shows whether
   each ran or skipped, and whether it passed. Locally, on macOS with rootful Podman 5.8.3, the image is present
   and the tests run.

## Deployment Plan

CI only. Each `test` job builds the image once, which adds its build time, mostly `apk add` and the two pinned
CLI downloads.

## Related Issues/PRs

1. The capsule integration tests added with the OCI capsule work, which have skipped in CI since.

## Checklist

1. [x] The image name and Dockerfile come from `runtime/images.edn`, their one canonical location.
2. [x] No new image or download: the base, Claude Code and Codex builds are already pinned in the Dockerfile.
3. [ ] CI shows the three tests running on Linux.
