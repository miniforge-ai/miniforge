<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(llm): stop what an agent CLI leaves in its process group when it exits

## Overview

When an agent CLI that miniforge started in a session of its own exits, normally or not, miniforge now
stops the processes still in that CLI's process group. Before this change only the failure paths and
miniforge's own exit stopped an agent's processes, and they list the agent's descendants while the agent
is alive. After a normal exit the agent's children are re-parented to init and are no longer listed, so a
child or a detached grandchild the agent left behind kept running.

## Motivation

An agent CLI can leave an MCP server, a language server or a backgrounded tool running when it exits. That
process can keep spending tokens, writing to the run's worktree, or holding the CLI's stdout open after the
run is over. The failure paths already stop the whole tree; the normal exit was the one path that did not.

## Layer

Infrastructure: the `subprocess` component's termination code and the llm client's agent process start.
Base branch: `main`.

## Changes

### `subprocess`: `group-leader` and `stop-group!`

1. `group-leader` reads the pid and start time of a child once it has started.
2. `stop-group!` runs once the leader has exited. It lists every process's group with
   `ps -A -o pid= -o pgid=` (output to a temp file, bounded wait), makes a `ProcessHandle` for each process
   in the leader's group at once, lists the groups again, and keeps only the handles whose pid is still
   listed in that group. It sends those SIGTERM, waits up to the grace period, sends SIGKILL and waits
   again, through the handles. It reuses `stop-tree!`'s signalling and waiting, split out as
   `signal-handles!` and `handles-awaited!`; `stop-tree!`'s behaviour is unchanged.
3. Every signal goes through `ProcessHandle.destroy` or `destroyForcibly`. There is no `kill` command and no
   negative pid anywhere in this change.
4. Each handle is made when the group is listed, and the signal goes through that handle. The pid is not
   looked up again with `ProcessHandle/of` before signalling. The JDK records a handle's start time when it
   makes the handle and, where the OS reports start times, signals only a process with that start time. A
   member that exits and whose pid is reused between the listing and the signal is therefore not signalled.
   The code says this in `member-handles` and the namespace doc.
5. Refusals. Each returns `{:stopped? false :refused reason}` with nothing signalled:
   1. no leader (`:no-leader`), or a listing that fails or lacks this process (`:unlisted`), the second
      listing included;
   2. a group id not greater than 1 (`:not-a-group`);
   3. this process's pid (`:own-process`) or this process's group (`:own-group`);
   4. a leader whose start time is unknown (`:leader-unknown`);
   5. a live process at the leader's pid now: with a different start time the pid was reused
      (`:leader-pid-reused`), with the same one the leader has not exited (`:leader-alive`).
6. Pid 1 and this process's pid are never members, whatever the listing says.
7. Why the leader's group is only the agent's processes: POSIX does not give a new process a pid that is
   still the id of an existing process group. The agent got its pid at start, so no group with that id
   existed then; the only group with that id is the one the agent created when the launcher called
   `setsid`. This also keeps this process's session out of reach: its processes carry other group ids. `ps`
   has no portable session id column (macOS's `sess` is a kernel address), so the session is not checked by
   id.

### llm: `agent-processes/start!`

Where the OS has a session launcher (`setsid` on Linux, perl's POSIX `setsid` on macOS), `start!` now
reads the agent's `group-leader` after the start and adds an exit callback. When the agent exits, the
callback runs `stop-group!` on a plain thread with the exit stop's grace period
(`:agent-process :exit-stop-grace-ms`). Processes start as before: the same command through the same
launcher. `in-own-session` now takes the launcher as an argument, so `start!` knows whether it was used.

### Streaming

The stream reader ends at EOF on the CLI's stdout. Before this change, a grandchild that inherited stdout
and stayed in the agent's group held the pipe open after the CLI exited. The read then waited until the
stream's stagnation or line timeout (120 s and 420 s by default) ended it as a timeout, and the grandchild
outlived the call. Now the exit callback stops that grandchild, the pipe closes, and the stream ends at EOF
within the grace period.

The existing path for a CLI that closes its output and does not exit is the opposite case.
`stop-stream-process!` waits up to `:process-join-timeout-ms` for the CLI and then stops its tree. The CLI
is alive during that wait, so its descendants are still listed; once it dies, the exit callback stops
whatever is left in its group. Neither path waits on the other. A grandchild that started a session of its
own still holds the pipe until the stream's timeout, as before.

## Known Limits

1. A process that starts a session or group of its own (`setsid`, `setpgid`, a daemonizing server, a shell
   with job control) is not a member of the agent's group and is not stopped.
2. A member that starts after the second listing is not stopped.
3. An agent that exits before its start time is read is refused as `:leader-unknown`, and nothing is
   stopped.
4. Without `ps` on PATH the listing fails, the stop is refused as `:unlisted`, and nothing is stopped.
5. Where neither `setsid` nor perl is on PATH, the agent runs in miniforge's group as before, and no exit
   callback is added.

## Testing

### New tests

1. `subprocess.termination-guard-test` calls the checks as pure functions and sends no signal. It covers
   every refusal, member filtering (pid 1, this process, other groups) and the `ps` listing. Every pid
   comes from this process, its oldest ancestor or a child the test starts.
2. `subprocess.termination-group-test` uses only children the test starts, through the same launcher the
   llm client uses. No pid is written by hand; each is read from a child's output.
   1. A leader in its own session starts a child that ignores SIGTERM and a detached grandchild, and
      exits 0: `stop-group!` stops both, the child by SIGKILL (`{:stopped? true :members 2}`).
   2. A live leader is refused as `:leader-alive` and keeps running.
   3. A process started without a session of its own exits, leaving a child in this process's group:
      there are no members, and the child keeps running.
3. `llm.agent-process-exit-test/test-an-exited-agent-leaves-nothing-in-its-group` starts a stub agent
   through `agent-processes/start!`. The stub starts a child and a detached grandchild that holds its
   stdout, then exits 0. Both are stopped, and its stdout reaches EOF.

### Counts

Every test namespace of `llm` and `subprocess` (35 namespaces): 354 tests, 1936 assertions, 0 failures.

### Mutants

The guard mutants edit pure checks in `termination.clj` and run only `termination-guard-test`, which sends
no signal. There are 12: each refusal in `group-refusal` removed in turn, pid 1, this process and other groups
let into `group-members`, and the `ps` columns swapped. All 12 were killed. A thirteenth showed that a separate
check for a missing listing was redundant, since a missing listing also lacks this process; that check was
removed.

Mutants of code that sends signals were not run: the rule for this machine is that they run in a container
or not at all, and they were not run in one. Not run:

1. `stop-group!` ignores the refusal and signals anyway.
2. `stop-group!` skips the second listing.
3. `stop-group!` looks each pid up again with `ProcessHandle/of` before signalling.
4. `stop-group!` sends no SIGKILL after the grace period.
5. `signal-handles!` signals handles that are no longer alive.
6. `agent-processes/start!` adds no exit callback.

By reading the tests, 1, 4 and 6 would make a test above fail: 1 signals the live leader in
`a-live-leader-is-refused-test`, 4 leaves the child that ignores SIGTERM running, and 6 leaves the stub
agent's processes running. 2, 3 and 5 change behaviour only when a member exits or a pid is reused during
the stop, which the tests cannot produce.

## Related Issues/PRs

1. The failure paths' tree stop: `subprocess/stop-tree!` and `llm-client.subprocess/destroy-process-tree!`.
2. The exit hook that stops every registered agent: `llm-client.process-registry`.

## Checklist

1. [x] Apache header and `^{:stratum N}` metadata on every changed Clojure file.
2. [x] Results returned as data; no new throws.
3. [x] Tests use only children they start; no literal or fake pid.
4. [x] No signal-path mutant run on the host.
5. [x] Process start unchanged.
