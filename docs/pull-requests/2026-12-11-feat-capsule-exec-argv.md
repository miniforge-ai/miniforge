<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(llm): exec functions that run the agent CLI in the task capsule

## Overview

Part of the governed-mode fix (N11 §6.1, §6.2). #2847 makes a governed run refuse to start an agent CLI on the
host. This PR adds the exec functions a governed client needs to run the CLI in the capsule instead, for both
the buffered and the streaming call: `llm/capsule-exec-fn` and the new `llm/capsule-stream-exec-fn`. Both run
the CLI in the capsule's checkout and deliver a prompt read on stdin as a file in the capsule. It does not give
them to a governed run's client yet: that wiring, the session-file mounts and the capsule preflight come in the
next PRs. Governed agent calls stay refused until then.

It uses `TaskExecutor/exec-argv` from #2966 (merged): the host argv that runs a command in an environment the
way `execute!` runs it.

## Motivation

A streaming call reads the CLI's output line by line while it runs, so the host runs the runtime's own exec
process (`podman exec`, `kubectl exec`) with the CLI inside the capsule. That process must not start in the
capsule's workdir path on the host, must reach the runtime the executor uses, and the in-capsule command must
stop when the host process is stopped.

## Changes in Detail

1. New namespace `llm-client.capsule-exec`. A capsule is a map of the executor, its environment id, the
   capsule workdir and the executor functions it needs (`:execute!`, `:copy-to!`, `:exec-argv`), so llm does
   not depend on dag-executor.
2. Both functions wrap the CLI in `sh -c` that changes to the capsule workdir first. With a prompt on stdin,
   the prompt is copied into the capsule as `/tmp/miniforge-prompt-<uuid>.txt` (the host copy is owner-only
   and removed after the copy), and the wrapper opens it as the CLI's stdin and removes it, or removes it
   when the workdir is missing and the CLI does not run. A host copy that cannot be made or written (a full
   temporary directory) is a failed result, `:capsule/prompt-copy-failed`, as a failed copy is. Before this, the
   buffered capsule function dropped `:stdin`, so a Codex call (prompt on stdin) got no prompt; and the
   Kubernetes executor ignores `:workdir`, so a buffered call there ran in the pod's default directory.
3. `capsule-stream-exec-fn` gets the argv from `exec-argv` with the stream's own total deadline (the progress
   monitor's `:max-total-ms`; the default when the monitor is missing or its value is nil or not positive, so
   the capsule deadline is never unbounded) and runs it through `stream-exec-fn` with `:runtime-exec` set to
   the argv's first element, the runtime binary the executor resolved, and no host working directory (the
   call's `:workdir` is a capsule path).
   1. The monitor's `:max-total-ms` is set to that deadline, so the host stops the stream when the capsule's
      supervisor ends the CLI. Only a missing or non-positive limit changes; the start time and progress stay.
      Before this, a nil limit threw in the host's timeout check and a negative one stopped the stream at once.
   2. `:backend-key` and `:network-monitor-opts` are not passed on, so the host's network-drop monitor does
      not run for a capsule stream. It probes the provider through the host's network and proxy, which need
      not be the capsule's, and could stop a stream that is working.
4. `stream-exec-fn` takes `:runtime-exec`, the runtime binary. Only a command whose first element is that
   binary is treated as the runtime's exec process; any other command gets the agent environment and its
   stdin as before, whatever the option says, so the option cannot hand an agent CLI the host's environment
   by mistake. The runtime's exec process:
   1. Keeps this process's environment, as the executor's own `execute!`, `copy-to!` and pod lookup do.
      The agent environment allowlist would drop `KUBECONFIG`, `CONTAINER_HOST`, `DOCKER_HOST` and `AWS_*`,
      so `kubectl` or `podman` would reach a different cluster or engine. The runtime does not pass the host
      environment into the capsule.
   2. Gets nothing on its stdin, which stays open until the process ends (the JDK closes it then). The
      deadline supervisor reads that stdin and stops the CLI when it closes, so stopping the host process
      stops the CLI in the capsule. Checked with podman 5.8.2 on this machine: `podman exec -i` returns when
      the command ends even while its stdin is still open.
5. `capsule-exec-fn` now takes the capsule map. It moved from `completion` to `capsule-exec`;
   `completion/capsule-exec?` still reads the mark. The one `src` caller,
   `runner-preparation/assemble-initial-context`, passes `dag-exec/execute!` and `dag-exec/copy-to!`. Nothing
   in `src` reads the `:execution/exec-fn` it builds, so no run changes.
6. `capsule-exec-fn` passes `:timeout-ms` to `execute!`: the new setting `[:exec :default-timeout-ms]` in
   `llm/client-defaults.edn` (600000, read by `completion/default-exec-timeout-ms`). The host
   `default-exec-fn` now reads the same setting in place of its `600000` literal, so a buffered call stops at
   the same limit on the host and in the capsule. Without it, each executor used its own default: none on
   Kubernetes (a week on the host), so a CLI that hung in the pod blocked the run, and 300000 ms on OCI. So a
   buffered capsule call on OCI now stops at 10 minutes, not 5.
7. An `execute!` result marked `:ok?` with no integer `:exit-code` is a failure (`:capsule/exec-result-malformed`),
   not exit 0.
8. Catalog keys `:capsule/env-refused`, `:capsule/prompt-copy-failed`, `:capsule/exec-failed`,
   `:capsule/exec-result-malformed` and `:capsule/exec-argv-failed`. A failed call returns
   `{:exit 1 :err <message>}`, as the exec functions do.

## Known Limits

1. `capsule-stream-exec-fn` has no `src` caller in this PR. The next governed-mode PR gives it and
   `capsule-exec-fn` to a governed run's client.
2. The prompt copy needs `sh` and a writable `/tmp` in the capsule (OCI writes it with `exec -i ... cat`;
   Kubernetes uses `kubectl cp`, which also needs `tar`). The image contract PR states these.
3. The capsule functions do not check the executor's kind. Given a worktree executor, `capsule-exec-fn` would
   run the CLI on the host through `execute!` and still carry the capsule mark (`capsule-stream-exec-fn` gets
   `:unsupported` from `exec-argv` and runs nothing). `runner-environment` refuses a worktree executor when it
   selects one (N11 §7.4), but a caller that passes its own `:executor` and `:environment-id` skips that
   selection, and `governed-capsule?` checks only that both are present. The PR that gives these functions to
   a governed run's client refuses a host executor there, however it was chosen.
4. `stream-exec-fn` checks the command against the binary the caller names, not against the runtime
   registry, which belongs to dag-executor. A caller that names the agent CLI itself as the runtime binary
   would give it this process's environment; the one caller names the first element of the executor's
   exec argv.

5. The wrapper removes the prompt file from the capsule's `/tmp` once `sh` runs it. If the call fails
   before that, because `execute!` fails or the stream's exec process does not start, the file stays in the
   capsule's `/tmp` until the capsule is released. It holds the prompt the agent would have read.
6. Kubernetes `copy-to!` runs `kubectl cp` with no deadline (`run-kubectl`), so a stalled copy of the prompt
   blocks the call before its deadline starts. OCI bounds the copy (`default-copy-timeout-ms`). The Kubernetes
   capsule PR gives the Kubernetes copy a deadline that stops `kubectl`.
7. A capsule stream that loses its network is stopped by the stream's idle and total limits, not by the
   network-drop monitor, so it is not reported as a network drop.
8. In the capsule the prompt file has the mode `cat >` gives it (0644 under umask 022). Every process in the
   capsule runs as the one capsule user, which is the agent's own, so no other user reads it there.

## Testing Plan

### New tests

`llm.capsule-exec-test`:

1. Buffered: the prompt is copied (text checked), the host copy is removed, and `execute!` gets the wrapper
   with the workdir, the prompt path and the CLI; without stdin nothing is copied; a failed copy runs nothing and
   removes the host copy;
   an executor error is a failed result with the catalog message; `execute!` gets the shared limit as
   `:timeout-ms`; a success with no exit code, or a non-integer one, is a failed result naming it.
2. `:env` entries are refused before any executor function is called, buffered and streaming, with the
   catalog message.
3. The wrapper run by the host's `sh`: the command runs in the workdir with the prompt file as stdin, and the
   file is gone afterwards; a missing workdir runs nothing, with or without a prompt file, and removes the prompt file.
4. The capsule deadline: the monitor's `:max-total-ms`; the stream's own default setting with no monitor, or a nil,
   zero or negative one.
   A stream call with no monitor, or a nil or zero one, passes that default to `exec-argv`.
5. Streaming, with `agent-processes/start!` recording each `ProcessBuilder`: the host starts only the exec
   argv, with this process's environment, `.directory` nil, and nothing written to its stdin; `exec-argv` gets
   the wrapped command and the monitor's deadline, and the monitor keeps it. The started process prints a line, then
   reads one from its
   stdin; the test writes that line when the first arrives, so the second line shows the stdin was not closed
   before then. The test replaces `subprocess/write-process-stdin!` with a counter, so a writer that closed the
   stdin itself would be caught by the nothing-written check, not by the second line.
6. `stream-exec-fn` given `:runtime-exec`, with real `sh -c true` processes: a command that runs the named
   binary keeps this process's environment and gets nothing on its stdin; with another binary named, or
   none, it gets the agent environment (a stand-in) and its stdin.
7. Streaming with no argv from the executor, or with a failed prompt copy: a failed result with the catalog
   message, and no host start; with no argv the prompt is not copied, so no file is left in the capsule.
8. Both functions carry the capsule mark.
9. With `completion/default-exec-timeout-ms` redefined, a capsule call's `execute!` and the host
   `default-exec-fn` both use the redefined limit; the limit is the client defaults'
   `[:exec :default-timeout-ms]`, a positive integer.
10. A stream whose monitor has a nil, zero or negative `:max-total-ms` starts on the host and runs to its end
    (`sh` printing a line); the monitor then has the default limit and its start time.
11. With `network-monitor/start-network-monitor!` replaced by a counter, a host stream with `:backend-key`
    starts the monitor and a capsule stream with the same options does not.
12. A prompt the host cannot write (its `toString` throws an `IOException`) is the catalog failure for both
    functions, and nothing is copied or run. A failure to make the host file goes through the same catch; no
    test makes `Files/createTempFile` fail, since it reads the JVM's temporary directory once.

### Updated tests

The tests that build a capsule exec function pass the capsule map: `agent-env-test` (whose stand-in
executor now reports an exit code), `system-prompt-test`,
`governed-client-test` (which now finds the CLI name in the wrapped command) and
`workflow.runner-preparation-test`, which now sends a prompt on stdin: it is copied into the capsule's
environment, and the command ends with the capsule workdir, the copied prompt and the CLI.

### Counts and mutants

The llm brick suite (345 tests, 2060 assertions) and the workflow brick suite (1177 tests, 4510 assertions), one run on
the head before the last commit, which adds one test. Their only failures (5 failures, 1 error) are in tests this PR
does not change:
`probe-through-local-proxy-test`, `probe-through-proxy-that-cannot-reach-provider-test`,
`the-announced-path-is-absolute-for-a-relative-root`. The same two suites on main (`a235fba21`), run the same way on
this machine, fail those tests too: a probe through a local proxy reports `:unreachable`; the checkpoint writer refuses
the `/Volumes/Work` ancestor of the relative root as unsafe.
The last commit was run under babashka, since the shared JVM slots were busy: the capsule namespaces
(33 tests, 251 assertions, 0 failures), mutant 20, and the llm brick (29 of 32 namespaces load
under babashka; 262 tests, 1597 assertions, 0 failures).
After merging main (`f16ac2d7d`), which changes none of this PR's files, again under babashka: the llm brick
(30 of 33 namespaces load; 265 tests, 1613 assertions, 0 failures) and the workflow brick (217 of 218 namespaces load;
1197 tests, 4585 assertions; only `the-announced-path-is-absolute-for-a-relative-root` fails, as above).
The namespaces that do not load use Java classes babashka lacks: `agent-process-exit-test`, `interface-test`,
`network-health-test` and `checkpoint-usage-test`. Mutants 1 to 20 were not run again after the merge.
The commit after the merge adds three test cases and mutants 21 to 23, under babashka: `capsule-exec-test`
(9 tests, 72 assertions, 0 failures) and the llm brick (30 of 33 namespaces load; 265 tests, 1617 assertions,
0 failures).
The commit for Copilot's third round adds three tests and mutants 24 to 27, under babashka: `capsule-exec-test`
(12 tests, 86 assertions, 0 failures) and the llm brick (30 of 33 namespaces load; 268 tests, 1630 assertions,
0 failures).

Each mutant below replaced one function, or one form in a source file, for a run of
the new tests, and each made them fail:

1. `env-refusal` that refuses nothing.
2. `capsule-command` that returns the CLI without the workdir wrapper.
3. `copy-prompt!` that copies nothing.
4. `stream-deadline-ms` that returns a fixed default instead of the monitor's deadline.
5. `stream-deadline-ms` that passes a nil deadline through, and one that passes a zero deadline through.
6. `stream-exec-fn` given the capsule workdir as the host process's directory.
7. `start-stream-process!` without `:runtime-exec`.
8. `start-stream-process!` that always applies the agent environment, and one that always writes the
   stdin.
9. `start-stream-process!` that honors `:runtime-exec` without checking the command's first element.
10. The stream path running the CLI after a failed prompt copy.
11. `assemble-initial-context` building the capsule without `:copy-to!`.
12. The stream path copying the prompt before it checks the exec argv.
13. `copy-prompt!` that removes the host copy only after a copy that worked.
14. `capsule-exec-fn` passing `{}` to `execute!`, with no limit.
15. `capsule-exec-fn` reading a missing exit code as 0.
16. `default-exec-fn` with its `600000` literal back in place of the setting.
17. The wrapper leaving the prompt file in place when the workdir is missing.
18. `capsule-exec-fn` failing only a nil exit code, not a non-integer one.
19. `completion/default-exec-timeout-ms` returning `600000` without reading the setting.
20. `capsule-stream-exec-fn` passing the monitor's `:max-total-ms` to `exec-argv` as it is, not through
    `stream-deadline-ms`.
21. `stream-deadline-ms` falling back to a `600000` literal, not the stream's own setting.
22. `capsule-exec-fn` accepting any number as an exit code, `0.0` included.
23. `stream-deadline-ms` passing a negative deadline through.
24. `copy-prompt!` without its `IOException` catch.
25. `capsule-stream-exec-fn` not setting the monitor's limit.
26. `capsule-stream-exec-fn` resetting the monitor's start time when it sets the limit.
27. `capsule-stream-exec-fn` passing `:backend-key` on.
28. `capsule-stream-exec-fn` setting the default limit on every monitor, a positive one included.

## Deployment Plan

No runtime change: the new functions are not given to any run's client yet.

## Related Issues/PRs

1. #2847 (merged): governed runs refuse a host CLI.
2. #2966 (merged): `TaskExecutor/exec-argv`.
3. Next: the session-file mounts, then the governed client wiring and capsule preflight, then the image
   contract.

## Checklist

1. [x] Failures returned as data, with messages from the catalogs.
2. [x] No host process gets the capsule's workdir as its directory, and tested.
