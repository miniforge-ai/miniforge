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

1. `.github/workflows/ci.yml`, `test` job: a step before "Project integration tests" runs
   `bb image:build-minimal`, which builds the `:minimal` image of `runtime/images.edn`, named and located by that
   file: `docker.io/miniforge/task-runner:latest` from `executor/docker/Dockerfile.task-runner`, with the
   Dockerfile's directory as the build context. That is the command the executor's `build-image!` runs. The step
   only runs the task and keeps its log (rule 740). The Dockerfile's base is alpine:3.19 pinned by digest. Its
   Claude Code and Codex downloads are pinned by version and sha256.
2. The step runs unless the job was cancelled, as the integration step does, and a failed build fails the job.
   Its output goes to `task-image-build.log`, which the job's log artifact now includes.
3. Two cases of `kubernetes_pod_images_test` still skip, since their images are neither built nor pulled here: its
   `:clojure` image case, and its init-container case, which uses the Kubernetes default image
   (`docker.io/library/alpine:latest`, `kubernetes-defaults.edn`).
4. `capsule_git_workdir_test.clj`: a helper, `server-ip`, picks the address the test's git HTTP server listens
   on. On Linux it is 0.0.0.0: under rootless Podman 5 with pasta, as on the runner, `host.containers.internal`
   reaches the host's own address and not its loopback, so the capsule's clone was refused. Elsewhere it stays
   127.0.0.1: on macOS the Podman machine forwards that name to the Mac's loopback, and a wider listener would
   open the test's server to the LAN and can raise the firewall's incoming-connection prompt mid-run.
5. `tasks/task_image.clj`, new, and its `bb.edn` task `image:build-minimal`: `build-command` gives the Podman
   argv for an images.edn entry, or nil for one with no Dockerfile; `build!` prints Podman's version and runs it,
   and for a key with no Dockerfile prints the bb-task catalog's `:task-image/no-dockerfile` and exits 1.

## Testing Plan

1. The workflow parses as YAML. `development/test/task_image_test.clj`: the shipped images.edn gives the
   `:minimal` argv above, whose Dockerfile exists, and the `:default` entry and an absent key give none.
   `bb image:build-minimal` with a stub `podman` on `PATH` ran `podman --version` and then that argv, and
   `build!` for `:default` printed the catalog message and exited 1.
2. This PR's CI runs are the first Linux runs of these three tests; each run's `integration-output.log` shows
   whether each ran or skipped, and whether it passed. Locally, on macOS with rootful Podman 5.8.3, the image is
   present and the tests run.

### Results

1. First CI run (run 51874011747, ubuntu-26.04 runner, rootless Podman 5.7.0), at commit 56e8f77360:
   1. The build step took 30 s, from 01:13:04 to 01:13:34, including the alpine base pull and the two CLI
      downloads.
   2. `capsule_session_mount_test` ran and passed, in 6.4 s.
   3. `kubernetes_pod_images_test` ran its `:minimal` case, which passed. Its `:clojure` and init-container cases
      printed `SKIP`, as Changes item 3 says. The namespace took 0.3 s.
   4. `capsule_git_workdir_test` ran and failed, in 10.5 s: the capsule's `git clone` of
      `http://host.containers.internal:<port>/repo.git` could not connect. Changes item 4 is the fix.
   5. The project integration step took 59.5 min, against 42.9 min on the last green main run before it. The
      three tests account for 17 s of that. The rest is spread across namespaces that do not use the image, the
      slowest of them 30 to 60 percent slower than on main, which points to a slower runner.
2. The failure reproduced in the Podman machine, as a non-root user with Podman 5.8.3 and pasta 2026-01-20:
   through pasta's host address, 169.254.1.2, a server on 127.0.0.1 refused the connection and a server on every
   interface answered.
3. With `server-ip`, `capsule_git_workdir_test` passes on macOS with rootful Podman 5.8.3, its server on
   127.0.0.1 as before: 1 test, 7 assertions. The next CI run shows the Linux side.
4. Second CI run (run 51893784047, ubuntu-latest runner), at commit 4cb825af76, with `server-ip`: the build step took
   32 s. `capsule_git_workdir_test` and `capsule_session_mount_test` ran, with no `SKIP` line, and
   `kubernetes_pod_images_test` ran its `:minimal` case, its other two cases printing `SKIP` as before. The miniforge
   project's integration tests, these three included, gave 1210 tests and 15245 assertions with 0 failures and 0
   errors. The step took 56 min, from 04:17:28 to 05:13:27.

## Deployment Plan

CI only. Each `test` job builds the image once, which adds its build time, mostly `apk add` and the two pinned
CLI downloads: 30 s on the first run.

## Related Issues/PRs

1. The capsule integration tests added with the OCI capsule work, which have skipped in CI since.

## Checklist

1. [x] The image name and Dockerfile come from `runtime/images.edn`, their one canonical location.
2. [x] No new image or download: the base, Claude Code and Codex builds are already pinned in the Dockerfile.
3. [x] CI shows the three tests running on Linux (run 51874011747).
4. [x] CI shows them passing on Linux (run 51893784047).
