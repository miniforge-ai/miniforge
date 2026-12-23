<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(dag-executor): a Kubernetes capsule with a read-only session mount, uid 1000 and bounded kubectl copies

## Overview

A step of the governed-mode fix (N11 §6.1, §6.2), after the OCI session mount (#3210). A governed agent CLI runs in
the task capsule, and its session files (the MCP config and the Claude hook settings) must be where the CLI
reads them but the agent cannot change them. The OCI capsule has that mount; the Kubernetes capsule refused
session files until now. It also ran as root on a writable root filesystem (`runAsNonRoot: false`,
`readOnlyRootFilesystem: false`), unlike the OCI capsule.

This PR gives the Kubernetes capsule:

1. The session mount at `/run/miniforge-session`, read-only in the task container. A `session-writer`
   container in the same pod writes and removes a session's files (`write-session-files!`,
   `remove-session-files!`).
2. A non-root user (uid 1000), a read-only root filesystem, and writable emptyDir volumes for `/tmp` and
   `HOME` (`/home/agent`), as the OCI capsule's tmpfs mounts provide.
3. `safe.directory` for its workdir, so git works there as uid 1000 (see Motivation).
4. A deadline on every `kubectl cp` and every session-file `kubectl exec`. They ran with no bound, so a stalled
   copy (the capsule client copies each prompt in with `copy-to!`, #3045) could hang the agent call.

## Motivation

The agent's policy hook and MCP config are its policy. If the agent can rewrite them, the hook is advisory.

A kubelet creates emptyDir volumes owned by root. With the pod running as uid 1000, git refuses the
workdir volume as "dubious ownership" (the CVE-2022-24765 check), so every git step in the capsule would
fail. The OCI capsule on Podman had the same failure; that fix (`workspace/safe-workdir-env`) is reused here:
one git config entry in command scope (GIT_CONFIG_*) that names the workdir and nothing wider.

## Changes in Detail

1. Pod `securityContext`: `runAsUser`, `runAsGroup` and `fsGroup` 1000, `runAsNonRoot: true`. Each
   container: read-only root, no privilege escalation, every capability dropped.
2. emptyDir volumes for `/tmp`, `/home/agent` (HOME is always set to it) and the session files, which the
   task container mounts read-only.
3. A `session-writer` container (same image, small resources) mounts the session volume read-write.
   `write-session-files!` runs `kubectl exec -i -c session-writer ... sh -c 'mkdir -p "$1" && cat > "$1/$2"'`
   with each file's content on stdin; `remove-session-files!` runs `rm -rf` on the session's directory. Both
   are bounded (item 8). A
   session id or file name that is not a plain name is refused before anything runs; a pod not in the
   cache is `:pod-not-found`; a failed exec returns its stderr.
4. The task container's env: the caller's (keys as strings), `HOME=/home/agent`, and `safe.directory` for
   the workdir, numbered after any GIT_CONFIG_* entries the caller sets.
5. The pod is annotated `kubectl.kubernetes.io/default-container: task`, and `kubectl exec` and
   `kubectl cp` pass `-c task`, so they reach the task container, not the writer.
6. `job-template.yaml` matches the spec.
7. The catalog drops `:kubernetes/no-session-mount`, now unused.
8. `client/run-kubectl-bounded` runs kubectl through `deadline-command/run!` with a deadline of
   `client/copy-timeout-ms` (120 s, as an OCI capsule's `default-copy-timeout-ms`), its stdin from bytes. A run
   that does not finish (the deadline, an interrupt, stdin or output not confirmed) is a failed reply whose
   `:err` is `:kubernetes/kubectl-stopped`, naming the kubectl subcommand, the bound and the reason; an
   interrupt stays set on the thread. `copy-to-pod`, `copy-from-pod` and both session-file calls use it.

## Behavior Changes

1. A Kubernetes capsule now runs as uid 1000 on a read-only root. An image that needs root, or writes
   outside `/workspace`, `/tmp` and `/home/agent`, fails there. The OCI capsule already ran this way.
2. HOME is `/home/agent` in the capsule, whatever the caller's env says.
3. Each pod runs a second, small container, the session writer.
4. A `kubectl cp`, or a session-file `kubectl exec`, still running after 120 s is stopped and fails
   (`:copy-failed` or `:session-files-failed`, with the `:kubernetes/kubectl-stopped` message).

## Known Limits

1. The policy hook can still be changed by the agent. The capsule hook runs `bb miniforge hook-eval`, and bb
   reads `bb.edn` from the working directory, which is the agent-writable checkout. The image contract PR
   moves the hook to a fixed-path command that does not read the checkout's `bb.edn`.
2. The session writer runs the task image, which needs `sh`, `mkdir`, `cat`, `rm` and `sleep`. The image
   contract PR states this.
3. An image whose own ENV sets GIT_CONFIG_* entries has entry 0 replaced: the pod spec does not read the
   image's ENV, so the workdir entry is numbered after the caller's entries only.
4. No kind cluster was run for this PR: the local kind clusters belong to other work in progress and were
   left alone. The Podman test below runs the shipped images under the task container's settings, read
   from the pod spec. The writer container and the `kubectl` calls are checked as data only, and the
   deadline as the call it passes to `deadline-command/run!`, whose own tests stop real processes.
5. The copy bound is fixed at 120 s, as on the OCI capsule; it is not a setting.
6. The Podman test cannot tell a read-only root from a root-owned writable one: uid 1000 cannot write `/`
   either way. The unit test checks `readOnlyRootFilesystem` in the spec.

## Testing Plan

### New tests

1. `dag-executor.kubernetes-session-mount-test` (unit, no cluster):
   1. Session files with `run-kubectl` stubbed: one exec into the writer per file with the content on
      stdin, `rm -rf` for removal, names that are not plain refused and nothing run, a missing pod refused
      for writing and removal, a failed exec returned for both.
   2. The pod spec: the pod and container security contexts, the task container's mounts (only the session
      mount read-only), HOME replaced, the caller's env kept, the safe.directory entry for the workdir, the
      writer's single read-write mount, the emptyDirs, the default-container annotation, and
      `kubernetes-task-token/mount-disabled?` still true with the new volumes (#3192).
   3. `kubectl cp` in both directions: `-c task`, the copy bound, and a failure returned as `:copy-failed`.
   4. `run-kubectl-bounded` with `deadline-command/run!` stubbed: the deadline starts with the call and is the
      given bound, the argv and stdin are passed, a stopped run's `:err` is the catalog message with the
      subcommand, bound and reason, and a finished run's reply is unchanged.
2. `projects/miniforge/integration/.../kubernetes-pod-images-test` (Podman): for each shipped task image
   present locally (`task-runner`, `task-runner-clojure`), `podman run` with the task container's user,
   read-only root, `no-new-privileges`, dropped capabilities, env, working directory and its emptyDir
   mounts as root-owned tmpfs (the session mount read-only), all read from `build-job-spec`. In it the
   root and the session mount are not writable, `/tmp` and `$HOME` are, git clones into the workdir, adds,
   reads status and commits, and `claude --version` and `codex --version` exit 0. It never pulls.

### Updated tests

1. `session-mount-test`: the Kubernetes refusal case is gone.
2. `environment-deadline-test` and `exec-argv-test`: `kubectl exec` argv carries `-c task`.

### Counts and mutants

These ran under babashka on this branch (based on main `471893380`); CI runs the brick suite on the JVM.

1. dag-executor brick suite: 55 of 55 namespaces, 606 tests, 2837 assertions passed, 0 failures, 1 error:
   `find-dockerfile-path-gives-a-jar-dockerfile-its-own-directory-test`, which builds a `URLClassLoader` by
   reflection; babashka's native image has no reflection entry for it. This PR does not change that test or
   the code it covers.
2. The Podman test, with Podman's local `task-runner` and `task-runner-clojure` images (no pull): 1 test, 12
   assertions, 0 failures.
3. 12 mutants, each run against the tests that cover it, all killed:
   1. The session mount writable in the task container (Podman test).
   2. No safe.directory entry (Podman test: git fails in the root-owned workdir).
   3. HOME not mounted (Podman test).
   4. A writable root filesystem (unit test; the Podman test cannot see it, Known Limits 6).
   5. The pod allowed to run as root (unit test).
   6. The caller's HOME kept.
   7. `kubectl cp` to the pod without `-c task`.
   8. `kubectl cp` from the pod unbounded (`run-kubectl`).
   9. A stopped run's reason dropped from `:err`.
   10. A session file written with no stdin.
   11. The deadline fixed at 1 s instead of the given bound.
   12. The removal's bound replaced (1 ms).

## Deployment Plan

Kubernetes capsule images must run as uid 1000 with a read-only root (Behavior Changes, 1). No config
change.

## Related Issues/PRs

1. #2847: governed runs refuse a host CLI. #3210: the OCI session mount. #3208: the OCI safe.directory fix,
   whose `workspace/safe-workdir-env` this uses. #3045: capsule exec paths; its Known Limits name the
   unbounded Kubernetes copy this bounds. #3211: the agent's capsule sessions use the session files. #3192:
   no service account token in task Pods.
2. Next: the governed client wiring; then the image contract.

## Checklist

1. [x] Failures returned as data, with messages from the catalogs.
2. [x] The session files are read-only in the task container, and tested.
