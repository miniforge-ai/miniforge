<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(dag-executor): the host argv that runs a command in a task environment

## Overview

Part of the governed-mode fix (N11 §6.1, §6.2): a governed run must start the agent CLI in the task capsule,
not on the host. #2847 makes a governed run refuse a host CLI. A streaming agent call reads the CLI's output
line by line while it runs, but `execute!` returns only when the command ends. So the stream needs the
runtime's own exec process (`podman exec`, `kubectl exec`) on the host, with the CLI inside the capsule.

This PR adds `TaskExecutor/exec-argv`: the host argv that runs a command in an environment the way `execute!`
runs it, for a caller that starts the process and reads its output itself. The next PR (`feat/capsule-exec-argv`)
builds the llm capsule exec functions on it. Nothing calls `exec-argv` in this PR.

## Changes in Detail

1. New `oci-cli.exec-args/exec-args`: the runtime CLI arguments that run a command in a container (`exec`,
   `-i` with a deadline, `-w`, env args, the container, the supervised command). `exec-in-container` now
   builds its arguments with it; the arguments are the same as before.
2. `exec-argv` on each executor:
   1. OCI: the runtime executable plus `exec-args`, with the in-container deadline supervisor when
      `:timeout-ms` is given.
   2. Kubernetes: `kubernetes-exec/exec-argv` on the job's pod, from the pod cache or looked up once and
      cached. Lookup errors are returned as results.
   3. Worktree: `:unsupported`, since its commands run on this host. Host-guarded delegates; unavailable
      returns its selection failure.
   4. A call with `:env` entries is refused (`:env-unsupported`, catalog message): per-call env files are
      removed after the executor's own call, which a caller-run process cannot do.
3. `dag-exec/exec-argv` and `dag-exec/copy-to!` on the interface.

## Known Limits

1. No caller in this PR; the capsule exec PR is the first.
2. A caller-run process gets the argv only: it must give the runtime CLI the environment the executor's own
   calls have (the capsule exec PR does).

## Testing Plan

### New tests

`dag-executor.exec-argv-test`:

1. A 60-second deadline puts the command under the supervisor: `sh -c <script> ...`, then the command.
2. OCI: with a deadline and workdir, `podman exec -i -w /workspace <id>` and the supervised command; without
   a deadline, no `-i` and no supervisor; `:env` refused with the catalog message naming the entries;
   `exec-in-container` given the same call passes the runtime the same arguments. That case fixes the
   deadline budget, so time spent before it is read cannot change the supervisor's argument.
3. Kubernetes: `kubectl exec <pod> -n <ns> -i --` and the supervised command, written out in the test; the
   pod is looked up once across two calls; a missing pod returns the lookup's error; `:env` is refused
   before any lookup, with the message naming the entries.
4. Worktree returns `:unsupported`; host-guarded returns its delegate's answer.

### Counts and mutants

One run of `exec-argv-test` and 9 related namespaces (the dag-executor interface, executor, Kubernetes, deadline
and OCI tests): 178 tests, 722 assertions, 0 failures, 0 errors. Each mutant below replaced one function for a
run of `exec-argv-test`, and each made it fail:

1. `exec-args` without the workdir.
2. `exec-args` without the supervisor (the deadline dropped).
3. The Kubernetes `exec-argv` without `-i`, so the supervisor gets no stdin.
4. `supervised-argv` that returns the command unsupervised.

## Deployment Plan

No runtime change: nothing calls `exec-argv`, and the OCI exec arguments are unchanged.

## Related Issues/PRs

1. #2847 (merged): governed runs refuse a host CLI.
2. Next: `feat/capsule-exec-argv`, the llm capsule exec functions, stacked on this PR.

## Checklist

1. [x] Failures returned as data, with messages from the catalog.
2. [x] New catches use `try+` (Kubernetes `exec-argv`).
