<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(llm, dag-executor): exec functions that run the agent CLI in the task capsule

## Overview

Second step of the governed-mode fix (N11 §6.1, §6.2). #2847 makes a governed run refuse to start an agent
CLI on the host. This PR adds the parts a governed client needs to run the CLI in the capsule instead, for
both the buffered and the streaming call. It does not give them to a governed run's client yet: that
wiring, the session-file mounts and the capsule preflight come in the next PRs. Governed agent calls stay
refused until then.

1. `TaskExecutor/exec-argv`: the host argv that runs a command in an environment the way `execute!` runs
   it, for a caller that starts the process and reads its output itself.
2. `llm/capsule-exec-fn` (buffered) and the new `llm/capsule-stream-exec-fn` (streaming). Both run the CLI
   in the capsule's checkout and deliver a prompt read on stdin as a file in the capsule.

## Motivation

A streaming call has to read the CLI's output line by line while it runs. `execute!` returns only when the
command ends, so the stream needs the runtime's own exec process (`podman exec`, `kubectl exec`) on the
host, with the CLI inside the capsule. That process must not start in the capsule's workdir path on the
host, and the in-capsule command must stop when the host process is stopped.

## Changes in Detail

### dag-executor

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

### llm

1. New namespace `llm-client.capsule-exec`. A capsule is a map of the executor, its environment id, the
   capsule workdir and the executor functions it needs (`:execute!`, `:copy-to!`, `:exec-argv`), so llm
   does not depend on dag-executor.
2. Both functions wrap the CLI in `sh -c` that changes to the capsule workdir first. With a prompt on
   stdin, the prompt is copied into the capsule as `/tmp/miniforge-prompt-<uuid>.txt` (the host copy is
   owner-only and removed after the copy), and the wrapper opens it as the CLI's stdin and removes it.
   Before this, the buffered capsule function dropped `:stdin`, so a Codex call (prompt on stdin) got no
   prompt; and the Kubernetes executor ignores `:workdir`, so a buffered call there ran in the pod's
   default directory.
3. `capsule-stream-exec-fn` gets the argv from `exec-argv` with the stream's own total deadline (the
   progress monitor's `:max-total-ms`, else the default; a monitor made with a nil `:max-total-ms` also
   gets the default, so the capsule deadline is never unbounded) and runs it through `stream-exec-fn`. The host
   process gets no working directory (the call's `:workdir` is a capsule path) and `:hold-stdin? true`.
4. `stream-exec-fn` takes `:hold-stdin?`: nothing is written to the process's stdin and it stays open until
   the process ends, then closes. The deadline supervisor reads that stdin and stops the CLI when it closes,
   so stopping the host process stops the CLI in the capsule. Checked with podman 5.8.2 on this machine:
   `podman exec -i` returns when the command ends even while its stdin is still open.
5. `capsule-exec-fn` now takes the capsule map. It moved from `completion` to `capsule-exec`;
   `completion/capsule-exec?` still reads the mark. The one `src` caller,
   `runner-preparation/assemble-initial-context`, passes `dag-exec/execute!` and `dag-exec/copy-to!`.
   Nothing in `src` reads the `:execution/exec-fn` it builds (#2847, finding 1), so no run changes.
6. Catalog keys `:capsule/env-refused`, `:capsule/prompt-copy-failed`, `:capsule/exec-failed` and
   `:capsule/exec-argv-failed`. A failed call returns `{:exit 1 :err <message>}`, as the exec functions do.

## Known Limits

1. `capsule-stream-exec-fn` has no `src` caller in this PR. The next governed-mode PR gives it and
   `capsule-exec-fn` to a governed run's client.
2. The prompt copy needs `sh` and a writable `/tmp` in the capsule (OCI writes it with `exec -i ... cat`;
   Kubernetes uses `kubectl cp`, which also needs `tar`). The image contract PR states these.
3. The capsule functions do not check the executor's kind. Given a worktree executor, `capsule-exec-fn`
   would run the CLI on the host through `execute!` and still carry the capsule mark
   (`capsule-stream-exec-fn` gets `:unsupported` from `exec-argv` and runs nothing). A governed run cannot
   get a worktree executor today (`runner-environment` refuses it, N11 §7.4). The PR that gives these
   functions to a governed run's client also refuses a host executor there.

## Testing Plan

### New tests

1. `dag-executor.exec-argv-test`:
   1. A 60-second deadline puts the command under the supervisor: `sh -c <script> ...`, then the command.
   2. OCI: with a deadline and workdir, `podman exec -i -w /workspace <id>` and the supervised command;
      without a deadline, no `-i` and no supervisor; `:env` refused with the catalog message naming the
      entries; `exec-in-container` given the same call passes the runtime the same arguments.
   3. Kubernetes: `kubectl exec <pod> -n <ns> -i --` and the supervised command, written out in the test;
      the pod is looked up once across two calls; a missing pod returns the lookup's error; `:env` is
      refused before any lookup, with the message naming the entries.
   4. Worktree returns `:unsupported`; host-guarded returns its delegate's answer.
2. `llm.capsule-exec-test`:
   1. Buffered: the prompt is copied (text checked), the host copy is removed, and `execute!` gets the
      wrapper with the workdir, the prompt path and the CLI; without stdin nothing is copied; a failed copy
      runs nothing; an executor error is a failed result with the catalog message.
   2. `:env` entries are refused before any executor function is called, buffered and streaming, with the
      catalog message.
   3. The wrapper run by the host's `sh`: the command runs in the workdir with the prompt file as stdin, and
      the file is gone afterwards; a missing workdir runs nothing, with or without a prompt file.
   4. The capsule deadline: the monitor's `:max-total-ms`; the default with no monitor or a nil one.
   5. Streaming, with `agent-processes/start!` recording each `ProcessBuilder`: the host starts only the
      exec argv, with `.directory` nil, and the call writes nothing to its stdin; `exec-argv` gets the
      wrapped command and the monitor's deadline. The started process prints a line, then reads one from its
      stdin; the test writes that line when the first arrives, so the second line shows the stdin was still
      open. With no argv from the executor, a failed result and no host start.
   6. Both functions carry the capsule mark.

### Updated tests

The tests that build a capsule exec function pass the capsule map: `agent-env-test`, `system-prompt-test`,
`governed-client-test` (which now finds the CLI name in the wrapped command) and
`workflow.runner-preparation-test` (which checks the command ends with the capsule workdir and the CLI).

### Counts and mutants

One run of the 6 changed test namespaces and 14 related ones (the llm stream and process tests, the
dag-executor interface, executor, Kubernetes and OCI tests), after merging the updated base: 311 tests,
1426 assertions, 0 failures, 0 errors. Each mutant below replaced one function for a run of the new tests, and each made
  them fail:

1. `exec-args` without the workdir, and without the supervisor (the deadline dropped).
2. `env-refusal` that refuses nothing.
3. `capsule-command` that returns the CLI without the workdir wrapper.
4. `copy-prompt!` that copies nothing.
5. `stream-deadline-ms` that returns a fixed default instead of the monitor's deadline.
6. `stream-exec-fn` given the capsule workdir as the host process's directory.
7. `start-stream-process!` without `:hold-stdin?`, so the prompt is written to the held stdin.
8. `stream-deadline-ms` that passes a nil deadline through, leaving the stream unbounded.
9. The Kubernetes `exec-argv` without `-i`, so the supervisor gets no stdin.
10. `supervised-argv` that returns the command unsupervised.

## Deployment Plan

No runtime change: the new functions are not given to any run's client yet, and the OCI exec arguments
are unchanged.

## Related Issues/PRs

1. #2847 (stacked on it): governed runs refuse a host CLI.
2. Next: the session-file mounts, then the governed client wiring and capsule preflight, then the image
   contract.

## Checklist

1. [x] Failures returned as data, with messages from the catalogs.
2. [x] New catches use `try+` (Kubernetes `exec-argv`, the held stdin's close).
3. [x] No host process gets the capsule's workdir as its directory, and tested.
