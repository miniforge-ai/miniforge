<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(dag-executor): a Podman task capsule has an empty read-only /run/secrets

## Overview

A task capsule that Podman runs now has an empty read-only tmpfs at `/run/secrets`. The capsule's run arguments
take the registry's `:default-mounts-mask` flag, the one the git helper container already takes. Docker declares
no such flag, so its capsules are unchanged.

## Motivation

1. Podman mounts the paths its `mounts.conf` names into every container it runs. The default line names
   `/run/secrets`.
2. A capsule's mounts should be the ones miniforge gives it: its scratch tmpfs paths and the mounts its launch plan
   names. A mount the runtime adds from its own config is neither.
3. The git helper container covers that path with an empty read-only tmpfs, through the registry flag. The task
   capsule did not take the flag.

## Changes in Detail

1. `oci-cli/container.clj`, `build-runtime-fs-args`: the arguments gain `(registry/flag kind :default-mounts-mask)`
   after the scratch tmpfs mounts. For Podman that is `--tmpfs /run/secrets:ro,nosuid,nodev,noexec,size=1k`. For a
   runtime with no such flag it is nothing. `create-container` already passes these arguments to `run`.
2. No `(case kind ...)`: the difference between runtimes stays in `runtime/registry.edn`.
3. The session mount is at `/run/miniforge-session`, outside the covered path.

## Testing Plan

1. `session-mount-test/test-oci-capsules-get-a-writable-home-and-an-allowed-session-mount`, new rows: for Podman
   the arguments hold one tmpfs under `/run`, the mask; for Docker none.
2. `capsule-default-mounts-integration-test/test-a-podman-capsule-has-an-empty-read-only-tmpfs-at-run-secrets`
   (miniforge project, real Podman): `create-container` starts a capsule from the default image (`images.edn`
   `:default`) with an untrusted plan and no network. In the capsule, the topmost mount at `/run/secrets` in
   `/proc/self/mountinfo` is a tmpfs mounted `ro`, and `ls -A /run/secrets` prints nothing. The test runs only where
   Podman answers and the image is local, never builds or pulls it, gives the capsule a ten-minute limit, and
   removes the capsule it starts. `create-container` runs `run` with no deadline of its own, so the test starts
   the capsule under `acquisition/with-acquisition-timeout` with its 60 s bound, which also removes a capsule that
   starts after the bound.
3. Results, on Podman 5.8.3 (linux/arm64): the live test and six dag-executor namespaces around the capsule's run
   arguments (`executor-runtime-selection-test`, `executor-test`, `session-mount-test`, `oci-cli-fake-runtime-test`,
   `oci-cli-git-helper-test`, `oci-cli-test`) ran 147 tests and 670 assertions with 0 failures and 0 errors. The
   live capsule showed a tmpfs mounted `ro` at `/run/secrets` with an empty listing, and no capsule was left
   afterwards.
4. All 59 dag-executor component test namespaces: 725 tests, 4065 assertions, 0 failures, 0 errors.
5. Mutant, in memory: with the registry answering nothing for `:default-mounts-mask`, the unit rows and the live
   test both fail (2 failures in 8 tests).
6. The bounded start, checked in memory: with the start made to outlive a 300 ms bound and create the capsule
   afterwards, the live test fails with the timeout in about 3 s, and no capsule is left.

## Deployment Plan

No setting to change. A Podman capsule started after this change has the tmpfs. A workload that read a file from
`/run/secrets` in a capsule no longer finds one there.

## Related Issues/PRs

1. #3561, the git helper container, which adds the registry flag. It is merged; this PR is based on main.

## Checklist

- [x] The capsule's run arguments take the registry flag
- [x] Unit rows for Podman and Docker
- [x] Live check on Podman
- [ ] Copilot review
