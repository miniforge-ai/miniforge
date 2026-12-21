<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(dag-executor): git can use an OCI capsule's workdir on Podman

## Overview

On Podman, an OCI capsule given a repo URL fails to start. The clone succeeds, then the next bootstrap
step, `git -C /workspace config user.email ...`, exits 128: git refuses the workdir as "dubious
ownership". This PR marks the capsule's workdir, and only it, as a safe directory for git.

## Motivation

The capsule runs as uid 1000 (`--user 1000:1000`) on a read-only root, and the executor mounts a tmpfs
at the workdir. Docker accepts `uid=`/`gid=` on a tmpfs, so there the workdir is uid 1000's. Podman
rejects those options, so the executor uses `mode=1777` instead, and the workdir is owned by the
container's root. Since 2.35.2, git refuses a worktree owned by another user (the check for
CVE-2022-24765), so every git command in the workdir fails, starting with the bootstrap's.

With no `:runtime-kind` configured, the executor probes Podman first. Governed mode runs every task in a
capsule.

### Reproduction on main

With Podman 5.8.2 and `docker.io/miniforge/task-runner:latest`, the OCI executor on main (9556bc7f5)
was asked for a capsule with `{:workdir "/workspace" :trust-level :trusted :branch "main" :repo-url
"http://host.containers.internal:<port>/repo.git"}`, the repo served from the same process. `acquire-environment!` returned:

```text
{:ok? false, :error {:code :container-command-failed, :message "Workspace bootstrap failed: [\"git\" \"-C\" \"/workspace\" \"config\" \"user.email\" \"miniforge@miniforge.ai\"]\nfatal: not in a git directory\n", :data {:cmd "[\"git\" \"-C\" \"/workspace\" \"config\" \"user.email\" \"miniforge@miniforge.ai\"]", :stderr "fatal: not in a git directory\n", :exit 128}}}
```

The clone ran; the step after it, `git -C /workspace config user.email`, exited 128. git reports
"not in a git directory" because it skips a repository it refuses on ownership. Run by hand in the
same image as uid 1000 on a root-owned `/workspace`, `git status` prints "detected dubious
ownership" and exits 128, and exits 0 with `GIT_CONFIG_COUNT=1 GIT_CONFIG_KEY_0=safe.directory
GIT_CONFIG_VALUE_0=/workspace` (git 2.43.7).

The executor's own steps, called one by one under babashka on main (the same Podman, image and served
repo): `create-container` returned ok, and `bootstrap-workspace!` returned:

```text
{:ok? false, :error {:code :container-command-failed, :message "Workspace bootstrap failed: [\"git\" \"-C\" \"/workspace\" \"config\" \"user.email\" \"miniforge@miniforge.ai\"]\nfatal: not in a git directory\n", :data {:cmd "[\"git\" \"-C\" \"/workspace\" \"config\" \"user.email\" \"miniforge@miniforge.ai\"]", :stderr "fatal: not in a git directory\n", :exit 128}}}
```

With this fix, the same steps under babashka, for an untrusted plan, returned
`{:ok? true, :data {:base-branch "main", :clone-url "http://host.containers.internal:<port>/repo.git", :base-sha "f5e5511..."}}`.

## Changes in Detail

1. `workspace/safe-workdir-env` (the namespace both executors share for git in the workspace): adds one
   git config entry in command scope, through
   `GIT_CONFIG_COUNT`/`GIT_CONFIG_KEY_n`/`GIT_CONFIG_VALUE_n`, that sets `safe.directory` to the workdir.
   git honors safe.directory only in protected config (system, global and command scope); the
   reproduction above shows git 2.43 honoring it from this env. The entry is numbered after the
   caller's `GIT_CONFIG_COUNT`, else the image's, so their entries stay in effect. Per-command
   credential config is already numbered after the container's count (`capsule-credential-env`), so it
   comes after this entry.
2. `oci-cli.launch/build-launch-plan`: a plan for a capsule given `:repo-url` carries that entry for its
   workdir (`:workdir`, default `/workspace`). It is added after the untrusted filter, which drops a
   caller's GIT_CONFIG_* tuples, so an untrusted capsule gets it too. The gate checks the plan with the
   entry in it, and the container is created from that plan.
3. `capsule-git/with-git-credentials`, which `execute!` applies to every command: a command's own
   GIT_CONFIG_* entries, when no credential's count comes before them, are now numbered after the
   container's count (`container-git-count`, one `inspect`, read only for such a command), as a
   credential's entries already were. Before, they were numbered from 0, and the command's
   `GIT_CONFIG_COUNT` hid the container's entries: the image's on any runtime, and with this PR the
   workdir's. Release's push retry (`token-auth-env`) is such a command when the executor resolved no
   credential: on Podman it would fail on ownership without this. A command's `GIT_CONFIG_COUNT` with no
   entries (a count of 0) gets the container's count too.

### Why the exact path

safe.directory guards against a repository planted by another user, for example in a shared parent
directory. In the capsule, the workdir is a mount only the capsule's own clone writes into. Naming that
path keeps the check for every other directory, which `*` would turn off.

### Not taken: cloning into a directory uid 1000 owns

Cloning into a subdirectory such as `/workspace/repo` would avoid the exception. It would change the
workdir contract: N11 §4.2 clones the repo into the workdir, capsule paths are relative to `:workdir`,
"tracked" means everything under it, and executors, images (`WORKDIR /workspace`) and callers use
`/workspace` as the repo root. Keeping that contract needs the exception.

## Behavior Changes

1. A capsule given a repo URL has `GIT_CONFIG_COUNT` one higher than before, with `safe.directory` set
   to its workdir. A capsule with no repo URL is unchanged.
2. On Podman, such a capsule now starts and git works in its workdir. On Docker nothing changes: the
   workdir was already uid 1000's.
3. A command run with GIT_CONFIG_* entries of its own and no credential now keeps the container's
   entries, the image's included (an `http.proxy`, say), on every runtime. Such a command costs one
   `inspect` more.

## Known Limits

1. A capsule with no repo URL gets no entry. If the agent runs `git init` in the workdir on Podman, git
   refuses it as before.
2. If the `inspect` that reads the container's count fails, the count reads as 0, as it did for
   credentials before this PR. A command's own entries then hide the workdir's, git refuses the
   workdir, and the command fails; it does not run with the check off.
3. The entry names the workdir as given, not its real path, so a `:workdir` given with a trailing slash
   or through a symlink may not match the path git checks. Every caller uses the default `/workspace`.
4. The Podman test skips where Podman or the minimal image is missing. CI neither builds nor pulls that
   image, so CI does not run it; the unit tests cover the plan and the numbering.
5. The Kubernetes capsule will run as uid 1000 on root-owned emptyDir volumes, with the same failure.
   Its PR, stacked on the session-mount PR, sets the same entry in the pod's env.
6. Under babashka, two acquire cleanup tests in `oci-cli-security-gate-test`
   (`acquire-removes-container-when-bootstrap-fails-test` and `-throws-test`) fail intermittently on the
   removal assertion. The cause is babashka-only and predates this PR: `without-interrupt` throws a
   ClassCastException on `(Boolean/valueOf (Thread/interrupted))`, after it has started the future
   that runs the removal, so the removal races the assertion. Issue #3058. Counts, each a fresh babashka
   process:
   1. The `-throws-test` alone: 2 failures in 20 runs on main, 1 in 20 with this PR.
   2. The whole namespace: 4 failing runs in 20 on main, 1 in 20 with this PR.

   On the JVM, `without-interrupt` waits for the removal. The runs below load the JVM's form under
   babashka (see Counts and mutants).

## Testing Plan

### New tests

1. `oci-cli-safe-workdir-test` (unit): with no git config the entry is 0 and the rest of the env is
   kept; after two entries of the caller's it is entry 2, and the caller's count wins over the image's;
   after the image's one entry it is entry 1, with the image's left to its ENV; with the image's count
   blanked, as an untrusted capsule has it, it is entry 0. A plan given a repo URL carries it for its
   workdir at either trust level, for the default workdir, and after an untrusted capsule's tuple is
   dropped. After an image's one entry, the plan's is entry 1 for a trusted capsule and entry 0 for an
   untrusted one, whose image tuple is blanked. A plan without a repo URL has no git config. A command
   with two entries of its own and no credential, with or without `:git-credentials?`, from a fresh
   executor and from one with a recorded remote, gets them as entries 1 and 2 after the container's
   one, with count 3, and the count is read for that command's container. A command's own count with no
   entries, 0 or empty, becomes the container's count. A command with no git config of its own, with or
   without `:git-credentials?`, gets none, and no `inspect`.

### Updated tests

1. `oci-cli-test`: `with-git-credentials-reads-keyword-keyed-env-test` passes a container count of 0. The
   three tests that run `execute!` with git config of their own and no credential now stub
   `container-git-count`, so none of them runs a real `inspect`.
2. `capsule-git-workdir-test` (Podman integration, `projects/miniforge/integration`): the OCI executor
   acquires a capsule with a repo URL served over git's dumb HTTP protocol by an http-kit server in the
   test process, reached at `host.containers.internal`. The clone has the repo's commit, `git status`
   exits 0 with no output, `git config --show-scope --get-all safe.directory` is `command /workspace`
   alone, and a file is added and committed with the identity the bootstrap set. It runs only where Podman and the minimal
   task image are already present, and never pulls.

### Counts and mutants

These ran under babashka, with `acquisition.clj` loaded with #3058's form replaced as the JVM reads it
(`(Thread/interrupted)`), so the bb-only race below does not show; CI runs the brick suite on the JVM.
They ran on the head after merging main (`f16ac2d7d`), which changes none of the OCI executor's files.

1. dag-executor brick suite: 53 of 53 namespaces loaded, 595 tests, 2747 assertions passed, 0 failures,
   1 error: `find-dockerfile-path-gives-a-jar-dockerfile-its-own-directory-test`, which errors the same
   way on main under babashka.
2. `oci-cli-safe-workdir-test` and `oci-cli-test`: 76 tests, 270 assertions, 0 failures.
3. `capsule-git-workdir-test` with Podman 5.8.2: 1 test, 7 assertions, 0 failures, on the first commit.
   Podman's VM is down now, so it was not run again after the later commits.
4. 15 mutants, each run against the two unit namespaces, all killed:
   1. No entry in the plan (also run against the Podman test, on the first commit).
   2. The entry only for a capsule without a repo URL.
   3. `*` in place of the workdir.
   4. The entry always numbered 0.
   5. The image's count ignored.
   6. The caller's count ignored.
   7. The wrong default workdir.
   8. The plan given `{}` in place of the image's env.
   9. The plan's entry added before the untrusted blanks.
   10. A command's own entries numbered from 0 when no credential resolved.
   11. A command without `:git-credentials?` left numbered from 0.
   12. The container's count read for every command.
   13. A command's own count with no entries left as it is.
   14. The count read for another container.
   15. The count read for every command that asks for credentials.

## Deployment Plan

No config change.

## Related Issues/PRs

1. Found while preparing the Kubernetes capsule's move to uid 1000 for the governed-mode fix (N11 §6.1,
   §6.2), after #2847.

## Checklist

1. [x] The exception names the workdir only.
2. [x] Reproduced on main with the real executor before the fix, and tested with Podman after it.
