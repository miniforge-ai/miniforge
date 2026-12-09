<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(llm): stop running agent CLIs when miniforge exits

## Overview

miniforge now stops every agent CLI process its llm client started when the
miniforge process exits. This covers SIGINT, SIGTERM, and `System/exit`,
under babashka and on the JVM. Each agent CLI process is stopped together
with its MCP servers and tool commands. Previously, a `bb miniforge run`
stopped with Ctrl-C exited 130, but its agent CLI kept running. The agent
was re-parented to init and continued to spend tokens and write to the run's
worktree.

## Motivation

This was observed on a Linux dogfood run on 2026-12-04, using Ubuntu 24.04
and the claude backend. SIGINT arrived during the implement phase. The
miniforge process exited with status 130, but the agent tree survived:

```text
PID  PPID ELAPSED STAT COMMAND
4429     1      77 Sl   claude -p --output-format stream-json --verbose --input-format text --mcp-config /tmp/miniforge-artifact-...
4448  4429  ...         bb ... (the context MCP server child)
```

The agent kept calling `mcp__context__context_read` for a run that no
longer existed until it was killed by hand.

`subprocess/destroy-process-tree!` already stops the tree when
`llm.cancellation` reports a cancellation. However, that path runs only
while a waiting thread notices the cancellation. When the process exits on
a signal, nothing tracked the live agent processes.

## Changes in Detail

1. **New namespace `llm-client.process-registry`.** It is a registry of the
   processes started through it that have not exited. It holds no global
   state and installs no hook, so tests use their own registries.
   - `start!` starts a `ProcessBuilder`'s process and registers it. A
     `Process.onExit` callback removes it when it exits. The process is
     registered before the callback is attached, so a process that has
     already exited is removed at once.
   - `stop-trees!` skips processes that have already exited. For each
     remaining process, it calls `subprocess/stop-tree!` from #2588. That
     function sends SIGTERM to the process and every process it started,
     sends SIGKILL to anything left, and waits a bounded time in each phase.
     All trees are stopped at once, so the stop takes at most twice the
     grace period, however many agents there are.
   - Each tree is stopped on a plain thread, not a `future`. The agent pool
     rejects new work once `shutdown-agents` has run, and the CLI calls it
     before exiting (the TUI path in `monitoring.clj`).
   - `stop-registered!` closes the registry, then calls `stop-trees!` on
     every registered process.
   - **A closed registry starts nothing.** When the exit stop kills an
     agent, the workflow thread keeps running during JVM shutdown. It can
     treat the stopped agent as a failure and start a retry agent before
     the JVM halts. The stop would not see that agent. To prevent this,
     `start!` checks the registry and registers the process under the same
     lock that closing takes. Once the registry is closed, `start!` throws
     an `:anomalies/interrupted` anomaly and starts no process. The start
     functions already threw when `ProcessBuilder.start` failed, and no
     catch in the llm component is specific to that `IOException`.
2. **New namespace `llm-client.agent-processes`.** It holds the one registry
   of agent CLI processes and the JVM shutdown hook that stops it.
   - `start!` starts an agent CLI through that registry, in a session of
     its own. A terminal's Ctrl-C signals its whole foreground process
     group. An agent left in miniforge's group could exit on it before the
     hook runs, and its children that ignore SIGINT, such as a
     non-interactive shell's `&` jobs, would be re-parented to init where
     the stop cannot find them. In a session of its own, the agent misses
     the Ctrl-C. The hook then finds it alive and stops its whole tree.
   - The session launcher is a command prefix from config, keyed by the
     JVM's `os.name`: `setsid` on Linux, and a `perl` one-liner calling
     `POSIX::setsid` on macOS. It is skipped when its program is not on
     PATH (`babashka.fs/which`). Windows has none. Both launchers exec the
     command, so the agent keeps its pid, its pipes, and its exit status.
     util-linux `setsid` forks only when its caller leads a process group.
     A process that `ProcessBuilder` has just started never does.
   - The hook is installed by a `delay` that the first `start!` forces, so
     it is installed lazily and at most once per process. The hook calls
     `stop-registered!` with the configured grace period.
3. **Wiring.** `subprocess/start-capture-process!` and
   `stream-exec/start-stream-process!` are the client's two ways of starting
   an agent CLI. Each now calls `agent-processes/start!` where it called
   `.start` on its builder. Nothing else in them changes. Every agent CLI
   the llm client starts, for every backend, goes through one of these two
   functions, so there is no branching on backend kind. Backend preflight
   probes start outside the llm client; see Notes.
4. **Config:** `llm/client-defaults.edn` adds
   `[:agent-process :exit-stop-grace-ms]`, set to 1000. Exit is delayed by
   at most about 2 seconds. It also adds
   `[:agent-process :session-launcher]`. The llm component now depends on
   `babashka/fs` 0.5.34, the version other components use.
5. **Message:** the catalog adds `:agent-process.system/exit-in-progress`.

The registry and the hook are in separate namespaces to keep each within
the three layers stratum-lint allows (SL003). The split also keeps the
generic registry free of process-wide state.

## Simple vs Easy

- Rejected: a shutdown hook in the CLI base that walks
  `ProcessHandle/current` descendants. It is easier to write, but it would
  also kill processes that are not agents, such as git or a container
  runtime. It would also couple the base to the llm layer's process
  lifetime.
- Rejected: removing processes that have exited by polling `isAlive`
  instead of using `onExit`. That keeps dead handles in the registry
  between polls and adds a timer thread.
- Rejected: polling a snapshot of each agent's descendants, so the stop
  could still reach the children of an agent that a Ctrl-C ended. A child
  started between polls escapes, and it adds a timer thread. Isolating the
  agent removes the cause: the Ctrl-C does not reach it.

## Testing Plan

1. `agent_process_exit_test.clj` has 6 tests and runs in about 110 ms:
   - A stub (`cat`) started through `agent-processes/start!` is registered
     while it runs. The start installed the exit hook, and the grace period
     is configured. After its stdin closes, the stub exits 0 and leaves the
     registry.
   - An agent CLI started through `start-capture-process!` and one started
     through `start-stream-process!` are both registered.
   - `stop-registered!`, called directly, stops a registered stub and its
     child. `ProcessHandle.isAlive` is false for both. The test redefines
     `future-call` to throw, as it does after `shutdown-agents`, so the
     stop must not depend on the agent pool.
   - `stop-trees!` does not signal a process that has already exited, and
     does not throw. A redefined `stop-tree!` records no call.
   - After `stop-registered!`, `start!` throws `:anomalies/interrupted`,
     and the registry stays empty.
   - A Ctrl-C to a terminal's whole foreground group misses the agent.
     A `bash` with job control stands in for the terminal. It starts a
     job, a shell that leads a process group of its own, as miniforge
     does. That shell runs the exact command `agent-processes/start!`
     would run. The test sends SIGINT to the whole group, then SIGTERM to
     the stub alone. The stub reports the first of the two to reach it.
     A shell runs pending traps in signal-number order, so a SIGINT that
     reached it is always the one reported. No sleep is needed. The stub
     reports SIGTERM, and the test takes about 10 ms. In 300 runs it
     passed every time. With the isolation removed, it failed in each of
     100 runs.
2. The stub tree is `sh -c "trap 'wait; exit' TERM; sleep 600 & echo $!; wait"`,
   rather than `sh -c 'sleep 600 & sleep 600'`. On SIGTERM it reaps its
   child, as an agent CLI stopping its MCP servers does. Without that, the
   killed child stays a zombie until PID 1 reaps it. In this container,
   PID 1 does not reap promptly, so `isAlive` stays true and the test would
   wait the full two grace periods.
3. Mutation checks: each of these changes fails its test.
   - Removing the already-exited filter.
   - Removing the closed check in `start!`.
   - Making the stop do nothing.
   - Removing the `onExit` deregistration.
   - Stopping each tree on a `future` instead of a thread.
   - Reverting either spawn site to `.start`. The failure names the path.
   - Starting the agent without the session launcher, whether
     `in-own-session` does nothing, `start!` skips it, or no launcher is
     found on PATH.

   The macOS `perl` launcher also passes the Ctrl-C test on Linux, where it
   was forced in place of `setsid`.
4. End-to-end, with real signals sent to the process, not run in the test
   suite. A script started a two-process stub tree through
   `start-capture-process!`, then kept starting one more stub agent every
   20 ms. The process ran with job control on, as a terminal's foreground
   job does. A non-interactive shell's background job ignores SIGINT.

   | Runtime | Signal | Exit | Live stubs | Survivors | Refused starts | Exit time |
   |---------|--------|------|-----------|-----------|----------------|-----------|
   | bb 1.13.229 (the `bb miniforge` task's paths and deps) | SIGINT | 130 | 145 | 0 | 84 | 2.0 s |
   | bb | SIGTERM | 143 | 147 | 0 | 96 | 2.2 s |
   | JVM (`clojure -M:dev`) | SIGINT | 130 | 161 | 0 | 67 | 1.6 s |
   | JVM | SIGTERM | 143 | 163 | 0 | 90 | 2.1 s |

   This stub tree does not reap its child, so the stop waits out its
   bounded phases on the zombie. With a tree that reaps its child on
   SIGTERM, exit took 22 ms under bb and 32 ms on the JVM. With session
   isolation added, the runs gave the same exit statuses, and no stub
   survived.

   Ctrl-C to the whole foreground group, as a terminal sends it, used
   `sh -c "sleep 6001 & wait"`. The root exits on SIGINT, and the `sleep`
   child ignores it:

   | Runtime | Exit | Survivors before isolation | Survivors after |
   |---------|------|----------------------------|-----------------|
   | bb | 130 | 1 (the `sleep`, re-parented to init) | 0 |
   | JVM | 130 | not run | 0 |

5. All llm test namespaces pass.

## Deployment Plan

None. The change takes effect the next time the CLI starts, with no action
needed.

## Related Issues/PRs

- Base branch: `main`.
- Depends on #2588 (merged): `subprocess/stop-tree!`, the
  polite-then-forced tree stop used here.

## Notes

- `process-registry/start!` throws its refusal instead of returning an
  anomaly, a deliberate reading of `exceptions-as-data` (005). The refusal
  is raised on the same channel as the `IOException` a failed
  `ProcessBuilder.start` already throws from that call. Returning an
  anomaly would give `start!` two failure channels, or would mean converting
  the whole spawn path to anomaly returns across the llm interface. Starting
  the process and stopping it at once would not throw, but the JVM could
  halt mid-stop and leave exactly the orphan the closed registry prevents.
- Exit statuses are unchanged: 130 on SIGINT and 143 on SIGTERM, as N5
  requires. A process stops only the agents it started itself, so a console
  following a workflow that runs elsewhere stops nothing.
- `llm/client-defaults.edn` has no Malli schema. This gap already existed;
  this change only adds one key.
- The llm message catalog keeps system-audience keys in `en-US.edn` under
  `.system/` names. The component has no `system.edn`, and the new key
  follows that existing convention.
- SIGKILL to miniforge still leaves agents running. No process can run code
  after it receives SIGKILL.
- Backend preflight probes are not registered. `preflight_probe.clj` starts
  each probe through `workflow-runner.process/run-cli-command` in the cli
  base, which calls `.start` itself. A probe is a one-shot prompt
  (`Reply with exactly {"ok":true}`) or `--version`. miniforge times it out
  at 30 s or 5 s, but if miniforge exits first, nothing stops the probe.
  Registering probes needs an llm interface function for the cli base to
  call, a separate layer, so it is left for a follow-up. `self-healing`'s
  `execute-resume!` also starts an agent CLI directly, but nothing calls it
  today.
- Behavior changes from session isolation:
  - A missing agent CLI is reported by the launcher, not by
    `ProcessBuilder.start`. `setsid` exits 127 and prints
    `setsid: failed to execute <cli>: No such file or directory`. The
    `perl` launcher exits with the errno. The client returns its usual
    error response for a non-zero exit, with that stderr, instead of
    `start` throwing an `IOException`. No code catches that exception
    specifically.
  - Agent CLIs have no controlling terminal. A tool that opens `/dev/tty`
    to prompt now fails at once instead of reading from the user's
    terminal.
  - Ctrl-Z and `Ctrl-\` now reach only miniforge. While miniforge is
    suspended, its agents keep running until their output pipes fill.
  - On Windows no launcher is configured. A console Ctrl-C reaches every
    process attached to the console, so an agent that exits on it before
    the hook runs can still leave children behind there.
- Each stop lists its process's descendants by scanning the process table.
  With about 160 agents, exit stayed within about 2 seconds. A stress run
  that had accumulated several thousand stubs took over 4 seconds to exit,
  and still left none running. miniforge runs far fewer agents than that.
- `capture-process-cleanup-test/timeout-kills-capture-process-tree-test`
  failed when the llm suite ran alongside a full `bb pre-commit` in the same
  container. It fails the same way on `origin/main` (`b509f09`) under the
  same load, so the failure predates this change. Its fake CLI exits 0
  within the 1 s timeout. Its bare `wait` does that only after its
  `sleep 600` child has ended. What ends the child was not identified.
  The test passes when the suite runs alone.

## Checklist

- [x] Agent CLI processes the llm client starts are registered on start
      and removed on exit
- [x] One lazily installed shutdown hook stops every registered tree
- [x] The hook works under babashka and on the JVM
- [x] No agent starts after the exit stop has begun
- [x] No branching on backend kind
- [x] A terminal's Ctrl-C misses the agent CLIs, so the exit stop finds
      each agent's whole tree
