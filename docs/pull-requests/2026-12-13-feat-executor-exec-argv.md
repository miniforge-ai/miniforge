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
   1. OCI: the runtime executable plus `exec-args`, under the in-container deadline supervisor with
      `:timeout-ms`, else `execute!`'s default (`default-exec-timeout-ms`, five minutes), so the command is
      always supervised as `execute!`'s is.
   2. Kubernetes: `kubernetes-exec/exec-argv` on the job's pod, from the pod cache or looked up once and
      cached. As in the Kubernetes `execute!`, the call's deadline is set before the lookup, the lookup ends
      at it, and the supervisor gets what is left (no deadline without `:timeout-ms`). Lookup errors, thrown
      ones included, are returned as results. An interrupted lookup, which the kubectl transports report as
      a failed reply with the thread's flag set, throws `InterruptedException` with the flag still set.
   3. Worktree: `:unsupported`, since its commands run on this host. Host-guarded delegates; unavailable
      returns its selection failure.
   4. A call with `:env` entries is refused (`:env-unsupported`, catalog message naming the keys, sorted
      as strings so keyword and string keys can be mixed): per-call env files are removed after the
      executor's own call, which a caller-run process cannot do.
3. `dag-exec/exec-argv` and `dag-exec/copy-to!` on the interface.

## Known Limits

1. No caller in this PR; the capsule exec PR is the first.
2. A caller-run process gets the argv only: it must give the runtime CLI the environment the executor's own
   calls have (the capsule exec PR does).
3. An empty command is not refused, as `execute!` does not refuse it: with a deadline the supervisor runs
   nothing and exits 0.

## Testing Plan

### New tests

`dag-executor.exec-argv-test`:

1. A 60-second deadline puts the command under the supervisor: `sh -c <script> ...`, then the command.
2. OCI: with a deadline and workdir, `podman exec -i -w /workspace <id>` and the supervised command; without
   a deadline, the same under `execute!`'s default deadline; `:env` entries refused with the catalog message
   naming them, string keys and mixed keyword and string keys (`{:A "1" "B" "2"}`), an empty `:env` map not
   refused; and, with a deadline, without one and with a nil `:timeout-ms`, `exec-in-container` given
   the same call passes the runtime exactly the arguments after `exec-argv`'s executable. That case starts
   the deadline at a fixed time and reads the budget from it, so time spent before it is read cannot change
   the supervisor's argument.
3. Kubernetes: `kubectl exec <pod> -n <ns> -i --` and the supervised command, written out in the test; the
   pod is looked up once across two calls; a lookup that takes 15 s of a 60 s deadline is given the call's
   deadline and leaves the supervisor 45 s (the test sets the clock the budget is read from, so the result
   does not depend on how long the test takes); without `:timeout-ms` the lookup gets no deadline; a missing
   pod returns the lookup's error; a lookup that throws gives an `:exec-failed` result with its message; a
   lookup interrupted inside `shell/sh` (no deadline) or inside the deadline transport throws
   `InterruptedException` with the flag set; `:env` entries, mixed keys included, are refused before any
   lookup, with the message naming them, and an empty map is not.
4. Worktree returns `:unsupported`; host-guarded returns its delegate's answer, `:unsupported` around a
   worktree executor as `guard-host-git` builds it; unavailable returns its selection failure.

### Counts and mutants

The dag-executor brick suite (44 namespaces), one run: 586 tests, 2545 assertions, 0 failures, 0 errors;
`exec-argv-test` alone holds 4 tests and 42 assertions. Each mutant below replaced one function, or one form in
a source file, for a run of `exec-argv-test`, and each made it fail:

1. `exec-args` without the workdir, and without the supervisor (the deadline dropped).
2. The Kubernetes `exec-argv` without `-i`, so the supervisor gets no stdin.
3. `supervised-argv` that returns the command unsupervised.
4. The OCI `exec-argv` without `execute!`'s default deadline.
5. The OCI and the Kubernetes `exec-argv` refusing an empty `:env` map, and each sorting the names with `sort`,
   which throws on mixed keys.
6. The Kubernetes `exec-argv`: an interrupt turned into a result; rethrown without the flag; the flag check
   after the lookup dropped; an Error turned into a result; a thrown lookup's message dropped.
7. The Kubernetes `exec-argv` deadline: none passed to the lookup; the supervisor given the full `:timeout-ms`;
   a fresh deadline taken after the lookup; a default budget when there is no deadline.
8. `exec-in-container` passing the runtime one more argument than `exec-argv` gives.
9. The unavailable executor giving an argv, and host-guarded giving its own argv instead of its
   delegate's.

## Deployment Plan

No runtime change: nothing calls `exec-argv`, and the OCI exec arguments are unchanged.

## Related Issues/PRs

1. #2847 (merged): governed runs refuse a host CLI.
2. Next: `feat/capsule-exec-argv`, the llm capsule exec functions, stacked on this PR.

## Checklist

1. [x] Failures returned as data, with messages from the catalog.
2. [x] New catches use `try+` (Kubernetes `exec-argv`).
