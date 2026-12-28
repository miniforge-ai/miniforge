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

Copilot's review of ca688c1fe3 found two more (threads 5062892596 and 5062892632), fixed here:

1. Each podman command ran through `shell/sh`, which has no timeout, so an `inspect`, `ps`, `image exists` or
   `rm` that stalled held the suite. Each now runs through `subprocess/run-bounded`, and one that does not exit by
   itself in time reads as failed. The poll gives each inspect at most the time left before its deadline, and
   starts none once that time is used up.
2. The lower bound used the time the poll saw the stop, which comes after the exit, so an early exit could pass.
   The test now also reads how long PID 1 ran from the runtime's own record (`StartedAt` to `FinishedAt` in
   `podman inspect`). PID 1 started before acquisition returned, so a capsule that reached its deadline ran at
   least from then to the deadline. The test compares durations, not times, so it does not depend on the Podman
   machine's clock matching the host's. That bound compares PID 1's run time with the time from the end of
   acquisition to the deadline, so an exit earlier than the deadline by less than the time acquisition took after the
   container started still passes it; the poll's lower bound is the other check.

## Changes in Detail

1. `projects/miniforge/integration/ai/miniforge/dag_executor/capsule_time_limit_test.clj` (new), next to
   `capsule_git_workdir_test`. It acquires an environment with `:deadline-ms` 2000 ms ahead and checks:
   1. PID 1 exits no earlier than the limit and by the limit plus a 5-second margin: `podman inspect`, exiting 0,
      reports the container stopped. By the runtime's record, PID 1 ran at least from the end of acquisition to the
      deadline.
   2. A command run after the limit (`execute!` of `true`) does not succeed, as the executor reports it.
   3. The stopped container is still there until release. Release reports `:released?`, and a `podman ps -a
      --filter name=^<name>$` that succeeds lists no container of the test's name.
2. `test-a-failed-runtime-command-is-never-read-as-a-stop-or-a-removal` runs the two readings with a runtime
   that always fails (`/usr/bin/false`): the wait for the stop gives the failed result, not a time, and the
   listing gives nil, not an empty list. A wait whose deadline has passed gives nil and starts no inspect.
3. `test-a-stalled-inspect-ends-the-poll-by-its-deadline` runs the wait with a stand-in that never answers (a
   temporary script running `sleep 60`). The wait ends by its 500 ms deadline plus a 3-second slack for the
   stalled command's stop, not after the 10-second command timeout, and reports the command as failed.
4. Every podman command the test runs, cleanup included, is stopped after at most 10 seconds.
5. It names its container with `container/container-name-for` of its own task id, and its `finally` removes
   only a container of that name, unless the listing shows none is left.
6. Without Podman or the minimal image it prints `SKIP capsule-time-limit-test: podman or <image> is not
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
4. After the second round of review fixes, run under the mutation runner where the minimal image is not present,
   so the capsule test prints `SKIP`: 3 runs with 0 failures and 0 errors. Warm, best of three, the stalled-inspect
   test takes 524 ms and the failed-command test 63 ms. Each mutant was caught: the poll starting an inspect past its
   deadline, 1 failure; each inspect given the whole command timeout, not the time left, 1; a stalled or unstarted
   command keeping its own exit, 1; a failed inspect read as a stop, 2; a failed ps read as no containers, 1. With
   each restored, 0 failures.
5. On 2026-12-28, run live under the mutation runner against Podman 5.8.3 (client 5.8.2) and the minimal image
   99532fb8cf6b: 4 runs with 0 failures and 0 errors, and no `SKIP` line. Warm, best of three, the capsule test takes
   3.08 s, the stalled-inspect test 519 ms and the failed-command test 36 ms. No container was there before or after
   the runs, and nothing was pulled or built.
6. clj-kondo reports nothing on the new file, and `bb lint:stratum-files` passes on it.

## Deployment Plan

Merge after the four merge gates pass. Test and doc only; no runtime change. CI builds the minimal image since
PR #3429, which this branch now includes, so the test runs there.

## Related Issues/PRs

1. PR #3332: the capsule keep-alive stops at the run's time limit. This test runs that path in a real container.
2. PR #3429 (merged): CI builds the minimal task image, so the capsule integration tests run there.

## Checklist

1. [x] Test fails when the keep-alive ignores the time limit or stops early
2. [x] A failed runtime command is never read as a stop or a removal
3. [x] A stalled runtime command cannot hold the suite
4. [x] Cleans up only the container it created, by its name
5. [x] Prints `SKIP` without Podman or the image
