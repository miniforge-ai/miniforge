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

### Review fixes

Copilot's review of 8f746a7c01 found three ways the test could pass without checking what it claims (threads
5061925170, 5061925198 and 5061925220), fixed here:

1. `run-state` read any `podman inspect` result other than `true` as stopped, so an inspect that failed passed as
   a stop. It now gives `:running` or `:stopped` only for exit 0 with `true` or `false`, and the failed result
   otherwise.
2. `containers-named` read a failed `podman ps` as an empty list, so a failed listing passed as a removal, and the
   release's own result was not checked. It now gives nil when ps fails. The test checks that release reports
   `:released?` and that the listing is `[]`.
3. The stop was checked only against an upper bound. It is now checked between the limit and the limit plus the
   margin: the keep-alive sleeps the time left at launch, rounded up to whole seconds, so PID 1 cannot exit before
   the limit.

## Changes in Detail

1. `projects/miniforge/integration/ai/miniforge/dag_executor/capsule_time_limit_test.clj` (new), next to
   `capsule_git_workdir_test`. It acquires an environment with `:deadline-ms` 2000 ms ahead and checks:
   1. PID 1 exits no earlier than the limit and by the limit plus a 5-second margin: `podman inspect`, exiting 0,
      reports the container stopped.
   2. A command run after the limit (`execute!` of `true`) does not succeed, as the executor reports it.
   3. The stopped container is still there until release. Release reports `:released?`, and a `podman ps -a
      --filter name=^<name>$` that succeeds lists no container of the test's name.
2. `test-a-failed-runtime-command-is-never-read-as-a-stop-or-a-removal` runs the two readings with a runtime
   that always fails (`/usr/bin/false`): the wait for the stop gives the failed result, not a time, and the
   listing gives nil, not an empty list.
3. It names its container with `container/container-name-for` of its own task id, and its `finally` removes
   only a container of that name, unless the listing shows none is left.
4. Without Podman or the minimal image it prints `SKIP capsule-time-limit-test: podman or <image> is not
   present`, as the other capsule tests do. It never pulls or builds an image.

## Testing Plan

1. Run locally with `MINIFORGE_TEST_PODMAN=/opt/podman/bin/podman`, a temporary `MINIFORGE_HOME`, and
   `clojure -M:test:integration` in `projects/miniforge`: 1 test, 5 assertions, 0 failures, 0 errors, on main at
   3c2b96a0c4. Warm, best of three, it takes 3.0 s. No container of the test's names was left after any of its 11 runs.
2. Mutation check: with `launch/keep-alive-command` giving `sleep infinity` whatever the time limit, the test fails
   2 assertions: PID 1 still runs past the limit and its margin, and the command run after the limit succeeds.
   Restored, it passes.
3. After the review fixes, run the same way under the mutation runner: 3 runs of 3 with 0 failures and 0 errors,
   and no `SKIP` line. Warm, best of three, the capsule test takes 3.26 s and the failed-command test 13 ms. Each
   mutant was caught: a failed inspect read as a stop, 1 failure; a failed ps read as no containers, 1; the
   keep-alive stopping at half the time left, 1 (the lower bound); `sleep infinity`, 2. With each restored, 0
   failures.
4. clj-kondo reports nothing on the new file, and `bb lint:stratum-files` passes on it.

## Deployment Plan

Merge after the four merge gates pass. Test and doc only; no runtime change. CI builds the minimal image since
PR #3429, which this branch now includes, so the test runs there.

## Related Issues/PRs

1. PR #3332: the capsule keep-alive stops at the run's time limit. This test runs that path in a real container.
2. PR #3429 (merged): CI builds the minimal task image, so the capsule integration tests run there.

## Checklist

1. [x] Test fails when the keep-alive ignores the time limit or stops early
2. [x] A failed runtime command is never read as a stop or a removal
3. [x] Cleans up only the container it created, by its name
4. [x] Prints `SKIP` without Podman or the image
