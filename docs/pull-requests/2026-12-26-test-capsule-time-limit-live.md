<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test(dag-executor): a real Podman capsule stops itself at its run's deadline

## Overview

Test only. `capsule-time-limit-test` acquires a real capsule from the minimal task image through the OCI
executor under Podman, with the run's deadline 2 seconds away, and checks that the capsule stops itself by
then (N11 §2.2). PR #3332 made the keep-alive, the container's PID 1, `/bin/sleep` for the time limit. Until
now no test launched a container to check that it ends.

## Motivation

PR #3332's tests check the keep-alive's command and the launch arguments. `keep-alive-path-integration-test`
and `task-image-healthcheck-integration-test` do not use Podman: in #3332's CI they ran in about 1 s and 24 ms,
with no `SKIP` line. Nothing started a container and watched its PID 1 exit at the limit, or checked what a
command run after the limit gets.

## Changes in Detail

1. `projects/miniforge/integration/ai/miniforge/dag_executor/capsule_time_limit_test.clj` (new), next to
   `capsule_git_workdir_test`. It acquires an environment with `:deadline-ms` 2000 ms ahead and checks:
   1. PID 1 exits by the limit plus a 5-second margin: `podman inspect` reports the container stopped.
   2. A command run after the limit (`execute!` of `true`) does not succeed, as the executor reports it.
   3. The stopped container is still there until release, and release leaves no container of the test's name
      (`podman ps -a --filter name=^<name>$`).
2. It names its container with `container/container-name-for` of its own task id, and its `finally` removes
   only a container of that name, if one is left.
3. Without Podman or the minimal image it prints `SKIP capsule-time-limit-test: podman or <image> is not
   present`, as the other capsule tests do. It never pulls or builds an image.

## Testing Plan

1. Run locally with `MINIFORGE_TEST_PODMAN=/opt/podman/bin/podman`, a temporary `MINIFORGE_HOME`, and
   `clojure -M:test:integration` in `projects/miniforge`: 1 test, 5 assertions, 0 failures, 0 errors, on main at
   3c2b96a0c4. Warm, best of three, it takes 3.0 s. No container of the test's names was left after any of its 11 runs.
2. Mutation check: with `launch/keep-alive-command` giving `sleep infinity` whatever the time limit, the test fails
   2 assertions: PID 1 still runs past the limit and its margin, and the command run after the limit succeeds.
   Restored, it passes.
3. clj-kondo reports nothing on the new file, and `bb lint:stratum-files` passes on it.

## Deployment Plan

Merge after the four merge gates pass. Test and doc only; no runtime change. In CI the test prints `SKIP`
until PR #3429, which builds the minimal image there, merges.

## Related Issues/PRs

1. PR #3332: the capsule keep-alive stops at the run's time limit. This test runs that path in a real container.
2. PR #3429: CI builds the minimal task image, so the capsule integration tests run there.

## Checklist

1. [x] Test fails when the keep-alive ignores the time limit
2. [x] Cleans up only the container it created, by its name
3. [x] Prints `SKIP` without Podman or the image
