<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(dag-executor): remove the container a failed OCI launch leaves

## Overview

When `run -d` fails after the runtime has created the container, for example when the container's start fails, the
container stays: Podman and Docker remove a container whose start failed only with `--rm`, which the launch does not
use. The acquire returns an error and no environment id, so nothing ever removes that container, and every later
acquire of the same task fails on the name conflict.

This PR labels each launch with an attempt id. When the create fails, throws or is interrupted, the acquire removes the
containers that carry this attempt's label, and deletes the session directory only once none is left. A container of
the same name that another attempt made has another label and is left in place.

## Motivation

Copilot found this on #3210 (thread 5038692288). The leftover container predates #3210: on main before it, a failed
`run -d` also returned the error with no cleanup. #3210 changed only that the session directory is deleted on that
path.

## Changes in Detail

1. `container.clj`: `create-container` takes an `:attempt` option. With it, the `run` gets
   `--label ai.miniforge.launch-attempt=<attempt>`. Without it, argv is unchanged.
2. `container.clj`: new `remove-attempt-containers` lists the attempt's containers with
   `ps -a -q --filter label=ai.miniforge.launch-attempt=<attempt>` and removes each by id with `rm -f`. `:released?` is
   true when the list succeeds and every removal succeeds (none listed counts), false otherwise. Each call has the
   release timeout.
3. `oci_cli.clj` (`acquire-environment!`): each acquire makes an attempt id, passes it to `create-container`, and on a
   failed or thrown create calls `remove-attempt-containers` through `without-interrupt`. An interrupted create
   returns with the thread's interrupt set, which would cut the cleanup's runtime calls short. The session directory
   is deleted only when the result is `:released? true`. Before this PR, it was deleted on every failed create.

## Behavior Changes

1. A container that a failed launch created is removed, so a later acquire of the task does not fail on its name.
2. A failed create costs one more runtime call (`ps`), and one `rm` for each container it lists.
3. When the list or a removal fails, the session directory is kept, so that task's name cannot be acquired again in
   this process. This matches `release-environment!` when its removal fails. Before, the directory was deleted.

## Known Limits

1. When the runtime service is down, `run -d` and the `ps` after it both fail. The directory is kept, and the task's
   name stays blocked in this process after the service comes back. Retrying the cleanup at the next acquire of the
   name is not done here.
2. An interrupted create kills the CLI process. If the runtime's service creates the container after the `ps` has run,
   that container is not removed, as before this PR.
3. Not run against a container runtime: the Podman VM on the test machine is down and Docker is off. Podman and Docker
   both document `run --label` and `ps --filter label=<key>=<value>`. nerdctl is not supported by the executor
   (`registry.edn`).

## Testing Plan

Run under babashka, with `without-interrupt` replaced by an equivalent that bb can evaluate. bb resolves
`(Boolean/valueOf (Thread/interrupted))` to the String overload. The JVM resolves the boolean one.

1. `session-mount-test`, 7 tests, 70 assertions, all passing. New cases in
   `test-an-oci-capsule-that-does-not-start-leaves-no-session-directory`:
   1. A create that fails, and one that throws, each clean up their own attempt: two distinct attempt ids.
   2. A create that fails, with the attempt's container not removed, keeps the directory, and the attempt removed is
      the one passed to `create-container`.
   3. A create that returns with the thread interrupted: the cleanup runs on a thread without the interrupt, the
      caller's interrupt is still set afterwards, and the directory is removed.
2. `oci-cli-test/a-launch-attempt-labels-its-container-and-removes-only-that-test`: the label reaches argv only with
   an attempt; with `run-runtime-timed` stubbed, the attempt's containers are listed and each removed by id, none
   listed is released with no `rm`, and a failed list or a failed removal is not released.
3. `oci-cli-test` (74 tests), `oci-cli-security-gate-test` (26), `oci-cli-fake-runtime-test` (9),
   `oci-cli-safe-workdir-test`, `exec-argv-test` and `oci-cli-container-test` pass. `oci-cli-image-test` has one
   error under bb, in `find-dockerfile-path-gives-a-jar-dockerfile-its-own-directory-test`: bb cannot construct a
   `URLClassLoader`. That test does not touch this change.
4. Mutants, each caught by a failing test:
   1. The directory deleted whatever the removal reports.
   2. The cleanup called without `without-interrupt`.
   3. A failed create deleting the directory as before, with no cleanup.
   4. A thrown create deleting the directory as before, with no cleanup.
   5. No attempt passed to `create-container`.
   6. A failed list counted as released.
   7. A blank line of `ps` output passed to `rm`.
   8. No label on the `run`.
   9. One successful removal counted as released (`some` for `every?`).

## Deployment Plan

No config change.

## Related Issues/PRs

1. #3210: the session directory this cleanup now keeps or deletes.

## Checklist

1. [x] Failures returned as data: `remove-attempt-containers` returns a result, and no new catch is added.
2. [x] Each runtime call is bounded by the release timeout.
3. [ ] Run against Podman (Known Limits, 3).
