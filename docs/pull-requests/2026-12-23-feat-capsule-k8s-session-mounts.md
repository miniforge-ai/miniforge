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
5. The image's global git config (identity, default branch) in HOME, written by an init container. As root
   the capsule read it from `/root/.gitconfig`; uid 1000 cannot, so commits in the capsule
   (`persist-workspace!`) would have had no author.

## Motivation

The agent's policy hook and MCP config are its policy. If the agent can rewrite them, the hook is advisory.

A kubelet creates emptyDir volumes owned by root. With the pod running as uid 1000, git refuses the
workdir volume as "dubious ownership" (the CVE-2022-24765 check), so every git step in the capsule would
fail. The OCI capsule on Podman had the same failure; that fix (`workspace/safe-workdir-env`) is reused here:
one git config entry in command scope (GIT_CONFIG_*) that names the workdir and nothing wider.

## Changes in Detail

1. Pod `securityContext`, the default for every container: `runAsUser`, `runAsGroup` and `fsGroup` 1000,
   `runAsNonRoot: true`, and `seccompProfile: RuntimeDefault` (a kubelet without `--seccomp-default`
   otherwise runs it unconfined, where Podman applies its default profile). Each container: read-only root,
   no privilege escalation, every capability dropped. The session writer overrides the user and group with
   1001 (item 3).
2. emptyDir volumes for `/tmp`, `/home/agent` (HOME is always set to it) and the session files, which the
   task container mounts read-only.
3. A `session-writer` container (same image, small resources) mounts the session volume read-write. It runs
   as uid and gid 1001, not the task's 1000, so the task's processes cannot reach it through `/proc` even if
   the pod's PID namespace were shared. Its script sets `umask 022`, so a session's directory is mode 0755
   and its files 0644 (group 1000 through `fsGroup`), readable by the task and by no one writable.
   `write-session-files!` runs `kubectl exec -i -c session-writer ... sh -c 'umask 022 && mkdir -p "$1" && cat > "$1/$2"'`
   with each file's content on stdin; `remove-session-files!` runs `rm -rf` on the session's directory. Both
   are bounded (item 8). A session id or file name that is not a plain name is refused before anything
   runs; a pod not in the cache is `:pod-not-found`; a failed exec, for any file, returns its stderr.
4. The task container's env: the caller's (keys as strings), `HOME=/home/agent`, and `safe.directory` for
   the workdir, numbered after any GIT_CONFIG_* entries the caller sets.
5. The pod is annotated `kubectl.kubernetes.io/default-container: task`, and `kubectl exec` and
   `kubectl cp` pass `-c task`, so they reach the task container, not the writer. The annotation key is a
   keyword, as the Job's other keys are. The Job is delivered as JSON, and
   `kubernetes-submission-integration-test` compares it with the parsed delivery, which keywordizes keys. With
   a string key, that test failed.
6. `job-template.yaml` matches the spec.
7. The catalog drops `:kubernetes/no-session-mount`, now unused.
8. `client/run-kubectl-bounded` runs kubectl through `deadline-command/run!` with a deadline of
   `client/copy-timeout-ms` (120 s, as an OCI capsule's `default-copy-timeout-ms`), its stdin from bytes. A run
   that the transport stops (the deadline, an interrupt, stdin or output not confirmed, the output limit,
   kubectl failing to start) is a failed reply (non-zero `:exit`) whose `:err` is the
   `:kubernetes/kubectl-stopped` message, naming the kubectl subcommand, the reason and the bound; an
   interrupt stays set on the thread. `copy-to-pod`,
   `copy-from-pod` and both session-file calls use it.
9. A `git-config` init container (same image, HOME mounted, nothing else) runs
   `resources/git-config-script` before the task container starts: `git config --global` with the shipped
   images' identity (`miniforge@miniforge.ai`, `Miniforge Task Runner`) and `init.defaultBranch main`.
   Global scope, as the image set it, so a repository's own config and `git -c` still win. In an image
   without git, such as the packaged default (`alpine`), it writes nothing and exits 0.
10. Readiness (`client/wait-for-pod-ready`) waits, within its deadline, until the Pod is Running and both
    `task` and `session-writer` (`resources/pod-containers`) report ready. A Pod can stay Running with one
    of its two containers terminated; any terminated container, one a webhook added included, fails
    acquisition (`:pod-failed`, `:kubernetes/container-ended`, naming it and its exit code). Admission
    (`kubernetes-pod-observation`) checks both containers again in the Pod JSON whose resource version it
    records, and refuses the Pod with `:kubernetes/containers-not-ready`.
11. The caller's env values are made strings before the workdir's git entry is added, as
    `build-env-vars` made them before, so a GIT_CONFIG_COUNT given as a number is read, not thrown on.
12. The workspace volume is mounted at the workdir (`:workdir`, else `/workspace`, in its normal form,
    `resources/capsule-workdir`), which is also the working directory, the safe directory and the acquired
    environment's `:workdir`. On the
    read-only root, a checkout at any other path would be unwritable. The job template mounts it at
    `{{WORKDIR}}`. `acquire-environment!` refuses, before any kubectl call, a workdir the volume cannot be
    mounted at (`resources/workdir-refusal`, `:workdir-refused`): a relative path, `/tmp`, HOME or the
    session mount, a directory above one (`/home`, `/`), or a path under the read-only session mount. The
    workdir is a path in the container, so it is read as a POSIX path with string operations, whatever the
    host's file system (`resources/workdir-segments`): it must start with `/`; empty and `.` segments are
    dropped and `..` applied, a `..` above the root refused; segment vectors are compared, so a mount is at
    or under the workdir when the workdir's segments are a prefix of the mount's.

## Behavior Changes

1. A Kubernetes capsule now runs as uid 1000 on a read-only root. An image that needs root, or writes
   outside `/workspace`, `/tmp` and `/home/agent`, fails there. The OCI capsule already ran this way.
2. HOME is `/home/agent` in the capsule, whatever the caller's env says.
3. Each pod runs a second, small container, the session writer.
4. A `kubectl cp`, or a session-file `kubectl exec`, still running after 120 s is stopped and fails
   (`:copy-failed` or `:session-files-failed`, with the `:kubernetes/kubectl-stopped` message).
5. Each pod runs an init container first. An image without git, such as the packaged default, gets no git
   config and starts as before.
6. Acquisition waits for both containers to be ready, not only for the Running phase, and fails when one
   has terminated.
7. A capsule whose workdir is not `/workspace` has its workspace volume at the workdir, and no volume at
   `/workspace`. The volume hides whatever the image has at that path: a workdir such as `/usr` leaves the
   task container without `sh`. A workdir of `/tmp` or `/home/agent`, which made a valid pod before, is now
   refused (Changes 12). The governed runner passes no workdir (`acquire-execution-environment!`), so it gets
   `/workspace`.

## Known Limits

1. The policy hook can still be changed by the agent. The capsule hook runs `bb miniforge hook-eval`, and bb
   reads `bb.edn` from the working directory, which is the agent-writable checkout. The image contract PR
   moves the hook to a fixed-path command that does not read the checkout's `bb.edn`.
2. The session writer and the init container run the task image, which needs `sh`, `mkdir`, `cat`, `rm`,
   `sleep` and `git`. The image contract PR states this, and can move the image's git config to a place every
   user reads, which would make the init container unnecessary.
3. An image whose own ENV sets GIT_CONFIG_* entries has entry 0 replaced: the pod spec does not read the
   image's ENV, so the workdir entry is numbered after the caller's entries only.
4. No kind cluster was run for this PR: the local kind clusters belong to other work in progress and were
   left alone. The Podman test below runs the shipped images under the task container's settings, read
   from the pod spec. The writer container and the `kubectl` calls are checked as data only, and the
   deadline as the call it passes to `deadline-command/run!`, whose own tests stop real processes.
5. The copy bound is fixed at 120 s, as on the OCI capsule; it is not a setting.
6. The Podman test cannot tell a read-only root from a root-owned writable one: uid 1000 cannot write `/`
   either way. The unit test checks `readOnlyRootFilesystem` in the spec.
7. CI has no Podman, so there the Podman test prints SKIP and asserts nothing; it ran locally for this PR
   (Counts). Kubernetes runs no image in CI.
8. Of the Pod's security fields, only the service account token is checked on the Pod Kubernetes admitted
   (`kubernetes-pod-observation`, which also checks the owner and both containers' readiness). A mutating
   webhook that changed the security contexts, made the session mount writable or shared the PID namespace
   would go unnoticed; the writer's own uid (Changes 3) covers the last of these.
9. The `task-runner-clojure` image sets `CLJ_CONFIG=/root/.clojure` and `CLJ_CACHE=/root/.clojure/.cpcache`,
   which uid 1000 cannot use, so its `clojure` CLI does not start in the capsule. This is not new to
   Kubernetes: the OCI capsule runs the same image as uid 1000 (the runtime registry's `:uid`). Checked on
   the local image: as uid 1000, `clojure -Sdescribe` exits 1 (`/root` is mode 700); with both set under
   HOME it exits 0. The image contract PR moves both into HOME.
10. A Pod refused because a container ended (Changes 10) is not deleted at acquisition, as a Pod that times
    out is not: acquisition has no cleanup step. Its Job ends at `activeDeadlineSeconds`, the task timeout.
11. The workdir check compares paths as strings, so it cannot see symlinks in the image. The local
    `task-runner`, `task-runner-clojure` and `alpine` images all link `/var/run` to `/run` (checked with
    Podman). A workdir of `/var/run/miniforge-session` is therefore not refused, and the runtime can mount the
    writable workspace over the read-only session mount. Only a caller-supplied `:workdir` can name such a
    path; no shipped caller sets one, and the default is `/workspace`.

## Testing Plan

### New tests

1. `dag-executor.kubernetes-session-mount-test` (unit, no cluster):
   1. Session files with `run-kubectl-bounded` stubbed: one bounded exec into the writer per file with the
      content on stdin, a bounded `rm -rf` for removal, names that are not plain refused and nothing run, a
      missing pod refused for writing and removal, a failed exec returned for both, and a write whose second
      file fails refused with that file's error.
   2. The pod spec: the pod security context with its seccomp profile, each container's (the writer as uid
      1001), the one init container (its script, HOME, only the home mount), the task container's mounts (only
      the session mount read-only), HOME replaced (the caller's given as a keyword), the caller's env kept,
      the safe.directory entry for the workdir, numbered after a caller's own GIT_CONFIG_* entry, the
      writer's single read-write mount, every volume an emptyDir, the default-container annotation, and
      `kubernetes-task-token/mount-disabled?` still true with the new volumes (#3192).
   3. `kubectl cp` in both directions: `-c task`, the copy bound, a success returned as ok and a failure as
      `:copy-failed`.
   4. `run-kubectl-bounded` with `deadline-command/run!` stubbed: the deadline starts with the call and is the
      given bound, the argv and stdin are passed, a stopped run fails (non-zero `:exit`) and its `:err` is the
      catalog message with the subcommand, bound and reason, and a finished run's reply is unchanged.
2. `projects/miniforge/integration/.../kubernetes-pod-images-test` (Podman): for each shipped task image
   present locally (`task-runner`, `task-runner-clojure`), `podman run` with the task container's user,
   read-only root, `no-new-privileges`, dropped capabilities, env, working directory and its emptyDir
   mounts as root-owned tmpfs (the session mount read-only), all read from `build-job-spec`. It first runs
   the init container's script in the same container, on the same HOME. In it the root and the session
   mount are not writable, `/tmp` and `$HOME` are, git clones into the workdir, adds, reads status and
   commits with the identity the script wrote (no `-c user.*`), and `claude --version` and
   `codex --version` exit 0. A second test runs the init container's command in the packaged default image
   (`alpine`, no git) as uid 1000: it exits 0. They never pull, and print SKIP for an image not present.
   The image lookup runs under a 30 s deadline (`deadline-command/run!`), so a Podman that does not answer
   makes them skip, not hang: checked with a stand-in `podman` that sleeps, which skipped all three images.

### Updated tests

1. `session-mount-test`: the Kubernetes refusal case is gone.
2. `environment-deadline-test` and `exec-argv-test`: `kubectl exec` argv carries `-c task`.
3. `kubernetes-readiness-test`: the Running phase case prints both containers ready, as the new jsonpath
   does; the Failed and Succeeded cases print no containers and check the `:kubernetes/pod-ended` message.
   `test-a-running-pod-is-ready-only-with-both-containers-ready`: a Running Pod with only `task` listed, the
   writer not ready, `task` not ready, then a Pending Pod with both ready, keeps polling until the Pod is
   Running with both ready (five reads, each with the exact container jsonpath); a Running Pod whose writer
   or task has terminated fails with `:kubernetes/container-ended` naming it.
4. `kubernetes-session-mount-test`: the caller's GIT_CONFIG_COUNT is a keyword key with a number value.
5. `kubernetes-readiness-integration-test`: its Running reply lists both containers ready, so the late
   and the cancelled reply are still refused by the deadline and interrupt checks, not by missing
   containers. Removing either check fails a test (two mutants, both killed).
6. `kubernetes-pod-observation-test/test-a-pod-is-admitted-only-with-both-containers-ready`: a Pod whose
   `task` is not ready, whose writer has terminated, with `task` missing, or with no container states, is
   refused with `:kubernetes/containers-not-ready`.
7. `kubernetes-pod-fixtures`: the observed Pod carries both containers, ready and running.
8. `kubernetes-session-mount-test`: a workdir of `/repo`, `/repo/` or `//x/../repo/.` is mounted, worked in
   and marked safe as `/repo`, and `/workspace` is not mounted; no workdir mounts it at `/workspace`.
   `test-a-workdir-the-volume-cannot-mount-at-is-refused`: each refused kind of workdir fails acquisition
   with `:kubernetes/workdir-refused` and runs no kubectl, among them `//tmp`, `/a/../tmp`, `/x/..`, `/..`,
   `/run` (above the session mount only), `relative` and the empty string; `/repo`, `/repo/`, `/tmp/repo`,
   `/tmp/./x`, a path under HOME, `/tmpx` and `/run/miniforge-sessionx` are not refused. The segments and
   normal form are checked directly too, `/a//b/./` giving `/a/b`.
9. `kubernetes-readiness-test`: a Failed Pod with terminated containers is reported by its phase
   (`:kubernetes/pod-ended`), not by a container. The tests' readiness deadline is 60 s, not 1 s: every case
   ends on a read, so the deadline only bounds a regression and no case depends on timing.
10. `kubernetes-admission-test/test-the-environment-records-the-workdir-the-pod-uses`: the acquired
    environment's `:workdir`, which the capsule client runs the CLI in, is the normal form the Pod mounts
    (`/repo` for `/repo/` and `//x/../repo/.`, `/workspace` for none).

### Counts and mutants

These ran under babashka on this branch (based on main `471893380`); CI runs the brick suite on the JVM.

1. dag-executor brick suite: 55 of 55 namespaces, 610 tests, 2932 assertions passed, 0 failures, 1 error:
   `find-dockerfile-path-gives-a-jar-dockerfile-its-own-directory-test`, which builds a `URLClassLoader` by
   reflection; babashka's native image has no reflection entry for it. This PR does not change that test or
   the code it covers.
2. The Podman tests, with Podman's local `task-runner`, `task-runner-clojure` and `alpine` images (no pull):
   2 tests, 13 assertions, 0 failures.
3. 52 mutants, each run against the tests that cover it; all but one killed:
   1. The session mount writable in the task container (Podman test).
   2. No safe.directory entry (Podman test: git fails in the root-owned workdir).
   3. HOME not mounted (Podman test).
   4. No git identity in the init script (Podman test: the commit fails).
   5. The init script failing in an image without git (Podman test).
   6. A writable root filesystem (unit test; the Podman test cannot see it, Known Limits 6).
   7. The pod allowed to run as root.
   8. No seccomp profile.
   9. The writer as the task's uid.
   10. The init container without HOME.
   11. The caller's HOME kept.
   12. The caller's keyword keys kept (`update-keys` dropped).
   13. The safe.directory entry always numbered 0.
   14. `kubectl cp` to the pod without `-c task`.
   15. `kubectl cp` from the pod unbounded (`run-kubectl`).
   16. `copy-to-pod` failing every copy.
   17. A stopped run's reason dropped from `:err`.
   18. A stopped run answered with exit 0.
   19. The deadline fixed at 1 s instead of the given bound.
   20. A session file written with no stdin.
   21. Only the first session file's exec checked.
   22. The removal's bound replaced (1 ms).
   23. Readiness on the Running phase alone.
   24. Readiness without the writer.
   25. Readiness without `task`.
   26. A terminated container ignored at readiness.
   27. A Running Pod's terminal phases not refused (the Failed and Succeeded cases).
   28. The admit clause without the Running phase.
   29. The jsonpath reading `lastState` instead of `state`.
   30. The caller's env values not made strings.
   31. No container check at admission.
   32. A terminated container ignored at admission.
   33. Readiness ignored at admission.
   34. One ready container enough at admission.
   35. The workspace volume always at `/workspace`.
   36. The workdir refusal not checked at acquisition.
   37. A directory above a capsule mount allowed.
   38. A path under the session mount allowed.
   39. A relative workdir allowed.
   40. The workdir compared without normalizing.
   41. A terminated container reported before a terminal phase.
   42. The workspace mount without the default workdir.
   43. `..` kept as a segment.
   44. `.` kept as a segment.
   45. A `..` above the root allowed.
   46. The pod spec given the workdir unnormalized.
   47. The mount prefix test reversed.
   48. "Under the session mount" as a string prefix (`/run/miniforge-sessionx` refused).
   49. The previous `java.io.File` check brought back: survives on macOS, as it must. There `java.io.File`
       follows POSIX rules and gives the same answer for every case; it differs only on a Windows host, where
       `/workspace` is not absolute. No test on a POSIX host can tell them apart, which is why the check no
       longer uses the host's file system.
   50. The environment record given the workdir unnormalized.
   51. The "at or above a mount" check without the session mount.
   52. The normal form joined without `/`.

## Size

MINIFORGE_PR_BUDGET_OVERRIDE: 647/600 reportable lines. The PR was at 595 when the merge-gate review found a
defect in its own workdir check: it read the container path with the host's file system rules, so on a
Windows host every workdir, the default included, was refused. The 34-line fix changes code this PR adds and
cannot land apart from it. It also moves the workdir check to `kubernetes-job-resources`, since
`kubernetes.clj` would otherwise pass the three-layer limit (SL003). The review of that fix added 13 lines:
the environment record takes the same normalized workdir as the Pod, and three tests close gaps it found.
Copilot's review then noted that the Podman test's image lookup had no timeout; bounding it added 5.

CI's integration step then ran until GitHub's six-hour limit on both heads, where it takes 37 to 57 minutes
elsewhere. The cause found: the default-container annotation had a string key, so
`kubernetes-submission-integration-test` failed. Its failure report prints the Job twice with the test's 4 MiB
value, a single line of more than 8 MB. Making the key a keyword fixes the test. The full integration run on
the JVM then took 42 minutes locally: the `miniforge` project passed 1096 tests, 0 failures. That the long line
stalled CI's log handling is the likely explanation, not a proven one: GitHub kept no log of the cancelled
step.

## Deployment Plan

Kubernetes capsule images must run as uid 1000, and as uid 1001 for the session writer, with a read-only
root (Behavior Changes, 1), and the cluster must allow the `RuntimeDefault` seccomp profile. No config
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
