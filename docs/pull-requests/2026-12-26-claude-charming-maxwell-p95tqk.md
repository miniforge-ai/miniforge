<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(dag-executor): the clojure CLI runs in a governed capsule

## Overview

The Clojure task image (`executor/docker/Dockerfile.task-runner-clojure`) now gives the capsule's user the
capsule's home directory, and no longer points the Clojure CLI at `/root`. `clojure` runs in a governed
capsule, and tools.deps keeps its Maven cache under `HOME`.

## Motivation

A capsule runs as uid 1000 on a read-only root, with `HOME=/home/agent` on a tmpfs. On the image as shipped,
no `clojure` call could run there, for two reasons:

1. The image set `CLJ_CONFIG` and `CLJ_CACHE` under `/root`, which uid 1000 cannot read, so the CLI stopped
   at `mkdir: Permission denied`.
2. Java takes `user.home` from `/etc/passwd`, not from `HOME`. The base image's uid 1000 is `ubuntu`, whose
   home is `/home/ubuntu`, on the read-only root. tools.deps could not create its Maven cache there.

So the implement `:load` gate (#2690) failed every governed change that wrote Clojure, and so did any verify
test command that runs `clojure`. #3036 left the image's user and paths to a later PR.

## Changes in Detail

1. `Dockerfile.task-runner-clojure`: the `CLJ_CONFIG` and `CLJ_CACHE` lines are gone. The CLI defaults both to
   `$HOME/.clojure`.
2. The same file runs `usermod --home /home/agent "$(id -nu 1000)"`, so uid 1000's passwd entry names the
   capsule's `HOME`. A base image with no uid 1000 fails the build.
3. `dockerfile_home_test.clj` (unit, runs in CI) reads the Dockerfiles:
   1. No image's ENV names a path under `/root`.
   2. The Clojure image's `usermod` line names `capsule-paths/home` and the uid each runtime in `registry.edn`
      and the Kubernetes executor run a capsule as.
4. `capsule_clojure_cli_test.clj` (project integration) acquires a capsule from the image on each supported
   runtime that has it, and runs `clojure -Spath`, `clojure -M -e` and `bb -e`. It never pulls or builds the
   image, and prints `SKIP` without it, or when the runtime does not answer `image inspect` within 30 s.

### Why the passwd entry and not `JAVA_TOOL_OPTIONS`

`-Duser.home` in `JAVA_TOOL_OPTIONS` would also move the Maven cache, but:

1. A run whose env sets `JAVA_TOOL_OPTIONS`, for a proxy or a truststore, replaces the image's value.
2. Every JVM prints `Picked up JAVA_TOOL_OPTIONS: ...` on stderr, which the load gate's error message carries.
3. `bb` is a native binary and does not read it. It does read the passwd entry.

Nothing here depends on the runtime: `registry.edn` and the executors are unchanged.

## Testing Plan

Docker 29.10.2 and Podman 4.9.3 (rootful, with runc), on amd64. The image was built from this branch's
Dockerfile and from main's, with three local differences: the session proxy's CAs and proxy settings were
added, and the `claude` binary came from its npm package, since `downloads.claude.ai` is not reachable here.
That binary's sha256 is the one the Dockerfile pins.

1. `capsule_clojure_cli_test`, on both runtimes:
   1. Main's image: 8 of 10 assertions fail. `clojure` exits 1 with `mkdir: Permission denied`, and `bb`
      reports `/home/ubuntu`.
   2. This branch's image: all 10 pass.
   3. A stub runtime that stalls on `image inspect`: the test prints `SKIP` after 30 s.
2. The load gate (`check-load`) through `dag/execute!`, on both runtimes, with no `:mvn/local-repo` set: a
   namespace that loads passes, and one that calls an undefined var fails with `No such var: d/absent`.
3. `kubernetes_pod_images_test`, which runs the image under the pod spec's settings in Podman: its Clojure
   image case passes.
4. `dockerfile_home_test`: 2 tests, 4 assertions pass. It fails on main's Dockerfile, and on this branch's with
   the `usermod` line removed, its home changed, its uid changed, or a `/root` path added on an ENV
   continuation line.

## Known Limits

1. The Maven cache is on the `HOME` tmpfs, so it is empty in each new capsule, and it counts against the
   capsule's memory limit. Both default to 512 MB. With 420 MiB written to `HOME` under a 512 MB limit, a
   JVM with a 200 MB heap was killed. A project with large dependencies needs a higher memory limit.
2. `clojure` writes `.cpcache` into the checkout, as it does on a host, and a capsule's work is staged with
   `git add -A`. A project that does not ignore `.cpcache` can have it committed. The load gate removes its own.
3. CI does not build the Clojure image, so `capsule_clojure_cli_test` prints `SKIP` there. #3429 builds only
   the minimal image.
4. nerdctl is not supported by the registry yet, so nothing ran on it.
5. arm64 was not built.

## Deployment Plan

An image already built under `docker.io/miniforge/task-runner-clojure:latest` is kept: `ensure-image!` builds
only a missing image. Rebuild it with the command in the Dockerfile's header, or remove it so that the next
governed run builds it.

## Related Issues/PRs

1. #2690: the load gate, whose doc records this failure.
2. #3036: pinned the image's downloads, and deferred this fix (its Known Limits, item 1).
3. #3210: `HOME=/home/agent` on a tmpfs.
4. #3332 (open) changes the same Dockerfile's `HEALTHCHECK`; the two do not overlap.

## Checklist

1. [x] `clojure -Spath` and `clojure -M -e` run in a capsule on Docker and Podman.
2. [x] The Maven cache is under `HOME`.
3. [x] No branch on `:runtime/kind`.
4. [x] A test that fails without the fix.
