<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(dag-executor): the Kubernetes executor runs a command in the caller's workdir

## Overview

The executor protocol's `execute!` and `exec-argv` take a `:workdir` that overrides the working directory. The OCI
executor applies it with `exec -w`. The Kubernetes executor ignored it, so every command ran in the Pod's working
directory. `kubectl exec` has no flag for a directory, so this PR wraps the command in a POSIX `cd`, as the capsule
LLM client already does for its own calls (`capsule-exec/run-in-workdir`).

Merge after #3275. On main, verify and the implementer's file collection still pass the host worktree path as
`:workdir` in a governed run. On Kubernetes they ran in the Pod's working directory by accident; with this PR they
would `cd` to a path the Pod does not have, as they already do on OCI. #3275 moves both to the capsule's checkout.

## Layer

Infrastructure adapter: the Kubernetes executor's exec argv and workspace commands. No caller changes.

## Motivation

Copilot found it on #3275: that PR's capsule file read and verify's test command pass the capsule's checkout as
`:workdir`, and on Kubernetes it was not applied.

Two governed callers name a directory other than the Pod's working directory:

1. The lint gate runs the linter again over the base tree, which it exports under the capsule's `/tmp`
   (`lint.base/tree-ctx` sets `:execution/capsule-workdir` to it). On Kubernetes that run went to the head checkout,
   so it found the head's own findings. `lint.base/outcome` then excused each of them as present in the base, and
   the gate warned where it should have denied. Since this PR, the base run reads the base.
2. Verify and the implementer's collection on main, which pass the host worktree path (see the Overview).

Every other governed caller passes `:execution/capsule-workdir`, the environment's `:workdir`, which is also the Pod's
`workingDir` (`kubernetes/build-job-spec`). Those run where they ran before.

## Changes in Detail

1. `kubernetes-exec`:
   1. New `run-in-workdir`, the script `cd "$1" || exit 1; shift; exec "$@"`.
   2. `exec-argv` takes `workdir`. When it is given, the command runs under `run-in-workdir`, inside the
      deadline supervisor, so the supervisor still bounds it. With nil, the argv is as before.
   3. `exec-in-pod` passes `(:workdir opts)`.
2. `kubernetes`:
   1. `exec-argv` (the protocol method, for a streaming caller) passes `(:workdir opts)`.
   2. `persist-workspace!` and `restore-workspace!` pass the caller's `:workdir`, or none. They defaulted it to
      `/workspace`, which had no effect before this PR. Applied, it would be wrong for an environment acquired
      with another workdir; with none, git runs in the Pod's working directory, which is that workdir.
3. Tests:
   1. `environment-deadline-test/exec-argv-test`: the argv with a workdir, with and without a deadline.
   2. `exec-argv-test`:
      1. `test-kubernetes-exec-argv`: the protocol method's argv with a workdir.
      2. `test-kubernetes-persist-and-restore-run-git-in-the-callers-workdir`: with a workdir and without one.
   3. `environment-deadline-integration-test/exec-in-pod-runs-in-the-callers-workdir-test`, through the stand-in
      `kubectl` that runs the argv on the host's `sh`. Given a workdir, with a deadline and without one,
      `pwd -P` prints it. Given a missing workdir, the result is exit 1 and the command does not run.

## Behavior Changes

1. A Kubernetes command with `:workdir` runs there.
2. A governed lint gate on Kubernetes compares the head's findings with the base tree's, not with its own.
3. A Kubernetes command whose `:workdir` does not exist in the Pod exits 1 without running, and `sh` says why on
   stderr. Before, it ran in the Pod's working directory. A caller cannot tell that exit 1 from the command's
   own; the stderr line can.

## Known Limits

1. Not run on a cluster: the tests use the stand-in `kubectl` and stubs.
2. No test runs the lint gate's base comparison through the Kubernetes executor; the integration test pins the
   executor running a command in the directory it is given.
3. `run-in-workdir` is a copy of the capsule LLM client's script: the two components cannot share it.

## Testing Plan

### Checks

1. On the JVM, `exec-argv-test`, `environment-deadline-test`, `environment-deadline-integration-test`,
   `interface-test` and every `kubernetes-*-test` of dag-executor (10 namespaces): 111 tests, 614 assertions,
   0 failures.
2. 4 mutants on the JVM, all killed:
   1. `exec-argv` ignoring the workdir: 7 failures.
   2. `exec-in-pod` dropping it: 4 failures.
   3. The protocol method dropping it: 1 failure.
   4. Persist defaulting it to `/workspace` again: 1 failure.
3. A fresh reviewer ran the wrapper under `/bin/sh` and `dash`, with and without the supervisor script. Spaces,
   `$` and quotes pass through, the exit status passes through, and the deadline still ends the command with 124.

## Size

`bb pr-budget`: 109 / 600.

## Deployment Plan

No config change. Merge after #3275 (Overview).

## Related Issues/PRs

1. #3275: the review thread that found it, and the verify and collection fixes this waits on.
2. #3254: the Kubernetes capsule.

## Checklist

1. [x] Both Kubernetes exec paths (`execute!` and `exec-argv`) and its workspace commands apply `:workdir`.
2. [x] A nil workdir gives the argv as before.
3. [x] Tests ship with the code; each change has a mutant (Checks 2).
