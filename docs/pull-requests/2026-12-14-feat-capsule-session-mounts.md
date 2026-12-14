<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(dag-executor): a read-only session mount and a writable HOME in every OCI capsule

## Overview

A step of the governed-mode fix (N11 §6.1, §6.2). A governed agent CLI will run in the task capsule, and
its session files (the MCP config and the Claude hook settings) must be where the CLI reads them but the
agent cannot change them. Today they are written into the capsule's checkout, which the agent can edit.

This PR gives every OCI capsule:

1. A session mount at `/run/miniforge-session`, read-only in the container, outside the checkout. The
   executor writes a session's files there with the new `write-session-files!` and removes them with
   `remove-session-files!`.
2. A writable `HOME` (`/home/agent`, a tmpfs), so the agent CLIs can keep their state on the read-only
   root.

Nothing writes session files yet: a later PR moves the agent's capsule sessions onto this mount. The
Kubernetes capsule gets the same mount in the next PR; until then it refuses session files.

## Motivation

The agent's policy hook and MCP config are its policy. If the agent can rewrite them, the hook is advisory.

## Changes in Detail

### Shared

1. New `dag-executor.capsule-paths`: the session mount and HOME paths, and the plain-name rules for
   session ids and file names (`invalid-names`). The interface exposes `capsule-session-mount` and
   `capsule-home`.
2. `TaskExecutor` gets `write-session-files!` (`[environment-id session-id {file-name content}]`, returns
   `{:dir <path in the capsule>}`) and `remove-session-files!`. A session id or file name that is not a
   plain name is refused (`:invalid-session-files`) before anything is written.
3. Worktree executor: `:unsupported` (it runs on this host). Kubernetes: `:unsupported` until the next PR.
   Host-guarded delegates; unavailable returns its selection failure.

### OCI executor

1. Each executor makes one session root under `java.io.tmpdir` (`miniforge-sessions-<n>`, mode 0755), and
   each container a directory in it, bind mounted read-only at `/run/miniforge-session`. Files are written
   on the host with mode 0644, so the capsule user (a subordinate uid under rootless Podman) can read them.
2. Acquire creates the container's directory only if it does not exist. If it exists, a capsule of the
   same name holds it, so acquire fails before it creates a container and leaves that directory alone.
3. The security gate's host-path allowlist includes that directory, so the mount is not sent for review.
4. The container's directory is removed when acquire fails after creating it, and on release once the
   container is gone. The empty root is removed at JVM exit.
5. `HOME=/home/agent` on a tmpfs, next to the existing `/tmp` tmpfs. `-e` wins over the `--env-file` that
   carries env-config's env (checked with Podman 5.8.2), so a caller's HOME does not replace it.
6. `container-name-for` names the container in one place.

### Catalog

`:executor/session-names-invalid`, `:executor/session-mount-missing`, `:executor/session-files-host` and
`:kubernetes/no-session-mount`.

## Behavior Changes

1. The OCI capsule sets `HOME=/home/agent`.
2. An OCI capsule now has one host bind mount, the session directory.
3. A second OCI acquire for a task id whose first 8 characters match a running capsule's now fails at the
   session directory, before the runtime reports the name conflict.

## Known Limits

1. The policy hook can still be changed by the agent. The capsule hook runs `bb miniforge hook-eval`, and
   bb reads `bb.edn` from the working directory, which is the agent-writable checkout. An agent that writes
   its own `bb.edn` there changes what the hook runs. The image contract PR closes this with a fixed-path
   wrapper that does not read the checkout's `bb.edn`.
2. The container runtime must be able to bind-mount paths under `java.io.tmpdir`. A Podman machine and
   Docker Desktop on macOS share `/var/folders`; Colima and Lima share only the home directory by default.
   Where the runtime cannot reach the path, acquire fails with `:container-create-failed` and the
   runtime's message, for example (Podman 5.8.2):
   `Error: statfs /var/folders/<...>/T/miniforge-sessions-<n>/miniforge-task-<id>: no such file or directory`.
   The fix is to share that directory with the runtime's VM, or to start the JVM with a `java.io.tmpdir`
   the VM shares.
3. On a host where `java.io.tmpdir` is a shared `/tmp`, other host users can read the session files: the
   capsule user is not the host user, so the files are world-readable. They hold the MCP config and the
   hook settings, not credentials.
4. A Kubernetes capsule has no session mount in this PR (`:unsupported`).

## Testing Plan

### New tests

1. `dag-executor.session-mount-test` (unit, no runtime):
   1. The OCI fs arguments carry the HOME tmpfs and `HOME=/home/agent`; the gate passes the session mount
      without review, and the launch plan carries it.
   2. OCI session files on a real temp directory: the read-only mount entry, no mount without a root, a
      container without a directory refused, an existing container directory not claimed again, modes
      0755/0755/0644, names refused, removal keeps the container's directory, a new root readable by all.
   3. Acquire with the runtime calls stubbed: a create that fails and a bootstrap that fails leave no
      directory (the second also removes the container); a started capsule has its directory, and release
      removes it.
   4. `delete-tree!` removes a link, not what it points to.
   5. Worktree and Kubernetes are unsupported; host-guarded returns its delegate's answer.
2. `projects/miniforge/integration/.../capsule-session-mount-test`: a real Podman capsule from the OCI
   executor, with the minimal task image (`docker.io/miniforge/task-runner:latest`). The task user reads a
   session file written after start; `/proc/mounts` shows the mount `ro`; writing, removing and adding a
   file fail; a second acquire for the same task id is refused and the first capsule's file is still
   there; `id -u` is 1000; `/` is not writable; `/tmp` and `$HOME` are; removal and release remove the
   directories. It runs only where Podman and that image are already present, and never pulls or builds.

### Updated tests

`oci-cli-fake-runtime-test`: the untrusted plan's `-e` values now start with `HOME=/home/agent`.

### Counts and mutants

1. dag-executor brick suite: 595 tests, 2723 assertions passed, 0 failures, 0 errors.
2. The new unit test and the Podman test, alone: 6 tests, 47 assertions, 0 failures.
3. 14 mutants, each run against the tests that cover it, all killed:
   1. The session mount read-write.
   2. No session mount.
   3. The session directory left off the gate allowlist (`with-session-mount`).
   4. No file or directory modes set.
   5. Session ids and file names not checked.
   6. `delete-tree!` following links.
   7. `claim-dir!` taking a directory that exists.
   8. No `HOME=/home/agent`.
   9. Release keeping the session directory.
   10. A failed create keeping it.
   11. A failed bootstrap keeping it.
   12. Acquire creating it with `create-dir!`, which takes one that exists.
   13. The gate checking the plan without the mount.
   14. The gate allowlist without the session directory (`security-gate-check`).

## Deployment Plan

No config change. Hosts whose container runtime cannot bind-mount `java.io.tmpdir` need it shared first
(Known Limits, 2).

## Related Issues/PRs

1. #2847: governed runs refuse a host CLI. #3045: exec functions that run the CLI in the capsule.
2. Next: the Kubernetes capsule's session mount, uid 1000 and read-only root; then the agent's capsule
   sessions use this mount; then the governed client wiring and the image contract.

## Checklist

1. [x] Failures returned as data, with messages from the catalogs.
2. [x] New catches use `try+`.
3. [x] The session files are read-only in the OCI capsule, and tested against Podman.
