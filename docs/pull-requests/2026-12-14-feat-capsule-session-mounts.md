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
4. The container's directory is removed when acquire fails after creating it (the create fails or
   throws, or a later step fails), and on release, in both cases only once the container is gone: a
   removal that reports `:released? false` keeps the directory, and so the name's claim. The empty root is
   removed at JVM exit.
5. `HOME=/home/agent` on a tmpfs, next to the existing `/tmp` tmpfs. `-e` wins over the `--env-file` that
   carries env-config's env (checked with Podman 5.8.2), so a caller's HOME does not replace it.
6. `container-name-for` names the container in one place.
7. A write makes only the session's own directory, never the container's. Once release has removed the
   container's directory, the write fails and makes nothing: making it again would keep the container's
   name claimed until the JVM exits.
8. A claim, a write and a delete of a session directory hold one lock (`session-files/dir-lock`). A write
   made while release deletes the container's directory could otherwise add a directory after the delete
   listed it; the delete would then fail, and release would leave the name claimed after the container was
   gone.

### Catalog

`:executor/session-names-invalid`, `:executor/session-mount-missing`, `:executor/session-files-host` and
`:kubernetes/no-session-mount`.

## Behavior Changes

1. The OCI capsule sets `HOME=/home/agent`.
2. An OCI capsule now has one host bind mount, the session directory.
3. A second acquire, on the same OCI executor, for a task id whose first 8 characters match a running
   capsule's now fails at the session directory, before the runtime reports the name conflict. On another
   executor, which has its own session root, the runtime's name conflict still fails it.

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
5. HOME is writable, and the agent CLIs read user-scope config from it (`~/.claude/settings.json`,
   `~/.claude.json`, `~/.codex/config.toml`). An agent can write config there that a later CLI call in the
   same capsule loads next to the session files. The governed client wiring PR must start each call with a
   HOME no earlier call could write, or the image contract must put the policy where user config cannot
   override it.
6. The Podman test checks, in the capsule, that removed session files are gone right after the host
   deletes them. That relies on Podman machine's virtiofs showing the delete at once, as it did in the runs
   here; the test reads the listing and the file, not the directory entry, which virtiofs keeps cached. A
   slower cache would fail that check.
7. The session mount is not relabeled for SELinux. No mount `build-mount-args` makes carries `:z` or `:Z`,
   before this PR too, so on a Linux host with SELinux enforcing the capsule may not read its session
   files. The Podman machine runs here passed without it. Whether `:Z` works on a Podman machine's virtiofs
   mounts could not be checked with the VM down, so the image contract PR, which runs on Podman, adds the
   relabel as a registry-declared mount option and tests it there.

## Testing Plan

### New tests

1. `dag-executor.session-mount-test` (unit, no runtime):
   1. The OCI fs arguments carry the HOME tmpfs and `HOME=/home/agent`; the gate passes the session mount
      without review, and the launch plan carries it.
   2. OCI session files on a real temp directory: the read-only mount entry, no mount without a root, no
      directory for a container name that is not plain (`..`, `.`), a container without a directory refused, an existing
      container directory not claimed again, modes
      0755/0755/0644, a session id or file name that is not plain refused for writes and removals (`..` and
      `a/b` included, with nothing removed), an owner-only session directory and file made readable by all again, removal
      keeps the container's directory, a write after the container's directory is removed fails and makes
      nothing, a new root readable by all. New directories and files get those
      modes from the usual umask (022) too; the root and the owner-only directory show that the code sets
      them. For a new container directory (`claim-dir!`) and a file (`write-files!` removes it and writes it
      again) no test here tells the code's mode from the umask's.
   3. Acquire with the runtime calls stubbed: the gate checks the read-only session mount and the container
      is launched with it; an existing container directory is refused before create, and its files kept; a
      create that fails or throws and a bootstrap that fails leave no directory (the bootstrap failure also
      removes the container), unless the container is not removed, which keeps it; two started capsules each have their
      directory, and releasing one removes
      only its own; a release whose container is not gone keeps its directory.
   4. `delete-tree!` removes a link, not what it points to. A delete started while a write is in progress
      waits for it, then removes the whole directory.
   5. Worktree and Kubernetes are unsupported, and an unavailable executor returns its selection error,
      for writes and removals; host-guarded passes both calls to its delegate.
   6. `build-mount-args`: a trusted plan follows each mount's flag, an untrusted one forces `:ro`; a
      `create-container` argv for a plan with the session mount carries it as `-v <dir>:/run/miniforge-session:ro`.
2. `projects/miniforge/integration/.../capsule-session-mount-test`: a real Podman capsule from the OCI
   executor, with the minimal task image (`docker.io/miniforge/task-runner:latest`), acquired `:trusted`
   so the mount is read-only by its own flag (an `:untrusted` capsule gets every mount read-only). The task user reads a
   session file written after start; `/proc/mounts` shows the mount `ro`; writing, removing and adding a
   file fail; a second acquire for the same task id is refused and the first capsule's file is still
   there; `id -u` is 1000; `/` is not writable; `/tmp` and `$HOME` are; removal and release remove the
   directories. It runs only where Podman and that image are already present, and never pulls or builds.
   The image check runs through `run-runtime-timed` with a 30 s limit, so a Podman that does not answer
   skips the test instead of hanging the suite.
   It has no sleeps; each exec is bounded at 30 s and each acquire at the default 120 s.

### Updated tests

`oci-cli-fake-runtime-test`: the untrusted plan's `-e` values now start with `HOME=/home/agent`.

### Counts and mutants

These ran under babashka on the head after merging main (`f16ac2d7d`); CI runs the brick suite on the JVM.
The run first reloads `oci-cli.acquisition` with `(Boolean/valueOf (Thread/interrupted))` unboxed: babashka
resolves that call to `valueOf(String)` and throws (#3058), which on the JVM it does not.

1. dag-executor brick suite: 53 of 53 namespaces, 598 tests, 2783 assertions passed, 0 failures, 1 error:
   `find-dockerfile-path-gives-a-jar-dockerfile-its-own-directory-test`, which also errors under babashka on
   main and passes on the JVM.
2. The session-mount unit tests alone: 7 tests, 61 assertions, 0 failures. Under babashka (1.12.217) the
   acquire tests that reach a bootstrap failure need `acquisition/without-interrupt` redefined to a direct
   call: babashka picks the `String` overload of its `Boolean/valueOf`, before this PR too. CI runs them on
   the JVM. The Podman test passed (1 test) on
   `6fb85c693`, before the merge with main and the last round of review fixes; Podman's VM is down now, so it
   has not run since.
3. 32 mutants, each run against the tests that cover it, all killed:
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
   15. A create that throws keeping the directory.
   16. `remove-files!` not checking names.
   17. `create-dir!` not setting the mode.
   18. Session ids not checked (`invalid-names`).
   19. Host-guarded removal sent to the delegate's write.
   20. `create-dir!` making the container's directory again (`createDirectories`).
   21. `build-mount-args` ignoring `:read-only?`.
   22. `create-container` dropping the mount arguments.
   23. An unavailable executor's write answering ok.
   24. An unavailable executor's removal answering ok.
   25. A worktree executor's removal answering ok.
   26. Release removing every container's directory under the root.
   27. `mounted-dir` not checking the container name.
   28. Release removing the directory when the container is not gone.
   29. `/` allowed in session ids and file names.
   30. A failed bootstrap removing the directory when the container is not gone.
   31. `delete-tree!` not holding `dir-lock`.
   32. `write-files!` not holding `dir-lock`.

## Deployment Plan

No config change. Hosts whose container runtime cannot bind-mount `java.io.tmpdir` need it shared first
(Known Limits, 2).

## Size

MINIFORGE_PR_BUDGET_OVERRIDE: 621/600 reportable lines. The overage is merge-gate fixes for three Copilot findings on
this PR's own code (a failed bootstrap keeps the session directory while the container is there, the bounded image
check in the Podman test, and one lock over claims, writes and deletes of session directories) with their tests.
Split from the code they fix, this PR would ship that code with the defects.

## Related Issues/PRs

1. #2847: governed runs refuse a host CLI. #3045: exec functions that run the CLI in the capsule.
2. Next: the Kubernetes capsule's session mount, uid 1000 and read-only root; then the agent's capsule
   sessions use this mount; then the governed client wiring and the image contract.

## Checklist

1. [x] Failures returned as data, with messages from the catalogs.
2. [x] New catches use `try+`.
3. [x] The session files are read-only in the OCI capsule, and tested against Podman.
