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

1. `group-leader` reads the pid and start time of a child once it has started, and, while it runs, its
   session id (`:session`, item 9) from `ps -A -o pid= -o sid=`. It lists again, up to 5 times in all, while
   the session id read is not the pid: the launcher's `setsid` can run just after the JVM's start returns.
   It keeps `:session` only when the id read is the pid. Any other id is the session the child was started
   in, the JVM's or its caller's, whose processes are not the agent's, so after 5 reads that never give the
   pid it leaves `:session` out. Where ps gives no session ids, `:session` is left out too. The start time is
   read before the session listing, which can take up to its timeout per read, so an agent that exits during
   the listing keeps its start time.
2. `stop-group!` runs once the leader has exited. It lists every process's group with
   `ps -A -o pid= -o pgid=` (output to a temp file, bounded wait; a temp file that cannot be made gives no
   listing), makes a `ProcessHandle` for each process
   in the leader's group at once, lists the groups again, and keeps only the handles whose pid is still
   listed in that group. It sends those SIGTERM, waits up to the grace period, sends SIGKILL and waits
   again, through the handles. It reuses `stop-tree!`'s signalling and waiting, split out as
   `signal-handles!` and `handles-awaited!`; `stop-tree!`'s behaviour is unchanged.
3. Every signal goes through `ProcessHandle.destroy` or `destroyForcibly`. There is no `kill` command and no
   negative pid anywhere in this change.
4. Each handle is made when the group is listed, and the signal goes through that handle. The pid is not
   looked up again with `ProcessHandle/of` before signalling. The JDK records a handle's start time when it
   makes the handle. When signalling, it reads the pid's start time again and signals only when the two
   match, or when either is unknown. A member that exits and whose pid is reused between the listing and
   that read is therefore not signalled. Known Limit 12 covers the rest of the window. The code says this
   in `member-handles` and the namespace doc.
5. Refusals. Each returns `{:stopped? false :refused reason}` with nothing signalled:
   1. no leader (`:no-leader`), or a listing that fails or lacks this process (`:unlisted`); the second
      listing is checked the same way before any signal;
   2. a group id not greater than 1 (`:not-a-group`); the leader's pid is looked up only after this check;
   3. this process's pid (`:own-process`) or this process's group (`:own-group`);
   4. a leader whose start time is unknown (`:leader-unknown`);
   5. a live process at the leader's pid now: with a different start time the pid was reused
      (`:leader-pid-reused`), with the same one the leader has not exited (`:leader-alive`);
   6. members listed, but none that started at least the ownership margin before the leader's `:exited`,
      the instant the exit callback saw the exit (`:ownership-unknown`, item 8). A group with no members is
      `{:stopped? true :members 0}`;
   7. a member still alive once the session listing is taken whose session id is not the leader's
      `:session`, or is missing (`:session-mismatch`), and a `:session` recorded with a session listing that
      gives no ids, or the reverse (`:session-unknown`), item 9. A member whose handle is dead by then exited
      after the group listing, or its pid is another process's; it is not signalled, so it is not checked.
6. Pid 1 and this process's pid are never members, whatever the listing says.
7. Why the leader's group is only the agent's processes: POSIX does not give a new process a pid that is
   still the id of an existing process group. The agent got its pid at start, so no group with that id
   existed then; the only group with that id is the one the agent created when the launcher called
   `setsid`. This also keeps this process's session out of reach: its processes carry other group ids.
8. That holds only while the group exists. Once every process holding the id as group or session id has
   exited, another process can take the id. If it then calls `setsid`, forks and exits before the listing,
   its children would be listed in the group. The exit callback therefore records the instant it saw the
   exit (`:exited`, before any listing), and `stop-group!` signals only when a listed member started at
   least the ownership margin before that instant (`ownership-shown?`). The id is freed only after the
   agent's exit, so a process that took it started later. A member that started before the exit is the
   agent's, which means the id was never freed and every member is the agent's. A member with no start time
   does not count. The margin, 2 s in `config/subprocess/termination.edn`, is there because on Linux the
   JDK reads a start time as the boot time in whole seconds plus the start tick, which can be off by up to
   about 1 s either way; without it, a process that took the id up to a second after the exit could read as
   started before it. Refusing can leave the agent's own processes running, those that started within the
   margin before the exit included; that is chosen over signalling processes not shown to be its.
   Agent startup is unchanged: an anchor process holding the group would close the window below, but it
   would change how agents start. A margin below 1000 ms is refused when the config loads.
9. A start time shows a member existed before the exit, not that it was in the agent's group then. After the
   id is freed and taken inside another existing session, an older process of that session can join the new
   group with `setpgid` and outlive its leader; its start time passes item 8. `setpgid` works only within
   one session, so `stop-group!` also requires every member to be in the agent's session: a session listing
   (`process-sessions`, `ps -A -o pid= -o sid=`) taken after the second group listing must give each member
   the `:session` `group-leader` recorded at launch (`session-refusal`). A group id reused inside another
   session carries that session's id and is refused. A new session with the agent's id cannot take in an
   older process, so item 8 covers that case; both checks are kept. Whether the listing gives session ids
   is read from the listing, not the OS name: ps rejects the `sid` keyword, as macOS's does, or lists this
   process with no session id above 0. Where it gives none and none was recorded, as on macOS, the start
   time check stands alone rather than refusing, which would turn the cleanup off there.

### llm: `agent-processes/start!`

Where the OS has a session launcher (`setsid` on Linux, perl's POSIX `setsid` on macOS), `start!` now
reads the agent's `group-leader` after the start and adds an exit callback. When the agent exits, the
callback runs `stop-group!` on a plain thread with the exit stop's grace period
(`:agent-process :exit-stop-grace-ms`). Processes start as before: the same command through the same
launcher. `in-own-session` now takes the launcher as an argument, so `start!` knows whether it was used.

A new namespace, `llm-client.group-stops`, tracks each pending group stop as a promise. `start!` enrolls
it (`enroll!`) before the agent is registered. The exit callback runs the stop on a plain thread
(`group-stops/start!`), which delivers the promise in `finally` and only then removes it (`finish!`); a
refusal returns at once, so a stop with no group to clean is delivered at once. A launch that throws, such
as one the closed registry refuses, delivers its promise before rethrowing. The exit hook, after stopping
the registered agents, calls `await!`. It derefs each undelivered promise, taking in ones enrolled while it
waits, for up to two grace periods and `slack-ms` (1 s) in all. The slack is
`[:agent-process :exit-stop-slack-ms]` in `llm/client-defaults.edn`, checked by the `SlackMs` schema when
`group-stops` loads, with 1000 ms as the fallback when the key is left out.

Each ps listing, of process groups or of sessions, may take up to `:subprocess/listing-timeout-ms`, 10 s in
`config/subprocess/termination.edn`, checked by `TerminationConfig` with 10000 ms as the fallback. A listing
that takes longer is treated as missing, so the stop is refused. Recording a leader at agent startup can list
up to 5 times.

The promise is enrolled at launch, not at exit, because the registry's own exit callback can remove an agent
that exits normally before the group-stop callback runs. Enrolled at exit, a miniforge exit in that gap would
see neither the agent nor its stop, and `System/exit` would leave the agent's children running. A promise also
replaces the thread as the thing the wait watches: a thread published before `.start` is not alive, so a
`.join` on it returns at once and the wait would drop a stop that had not begun. The tracking has its own
namespace so that `agent-processes` stays within three layers.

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
6. The exit hook waits for group stops for at most two grace periods and 1 s. A stop still pending then,
   such as one whose `ps` hangs or whose thread could not be created, is left.
7. The ownership check compares two clock readings: a member's start time, as the OS reports it, and the
   instant the callback saw the exit. The margin covers the Linux start-time error. A clock step, such as an
   NTP correction, between a member's start and the exit reading, or between that reading and the listing,
   shifts the comparison by the step. A step larger than the margin in one direction can make a member that
   started after the exit read as started before it; in the other it only refuses stops. A callback that
   runs more than the margin after the agent's actual exit has the same effect. Either way, such a member
   counts as the agent's only if the group also emptied and the pid space wrapped to exactly the agent's
   pid.
8. When every remaining member was forked after the exit by a process that has since died, the stop is
   refused as `:ownership-unknown`, and those members are not stopped.
9. On macOS ps gives no session ids (`sid` is not a keyword, and `sess` reads 0), so the session check of
   item 9 under Changes does not run there. The case it closes remains: the pid space wraps onto the
   agent's pid, a job-control parent in another session moves an older child of its own into that group
   with `setpgid`, and the group's new leader exits, all between the agent's exit and the listing. That
   child passes the start-time check and is signalled.
10. Where ps gives session ids, an agent that exits before `group-leader` reads its session id, or whose
    launcher's `setsid` has not run by the fifth read, has no `:session`, and its stop is refused as
    `:session-unknown`. `group-leader` runs ps at each agent launch: once, or up to 5 times while the
    launcher's `setsid` has not yet run; on macOS, once, which fails.
11. In a container whose pid 1 does not reap orphans, as when miniforge itself is pid 1 with no init, a
    member killed after its parent exited stays a zombie. A zombie still has a process entry, which the JDK
    can count as alive; the stop then waits out both grace periods and reports `:stopped? false` although
    nothing is left running, and miniforge's exit waits that long too. The real-process tests here assume
    a reaping pid 1, as on a host or a container run with an init (`docker run --init`, tini). Detecting
    zombies through `/proc` is left out: it is Linux-only, and the members are already dead, so only the
    report and the wait would change.
12. The JDK's start-time check and its signal are two native calls. In OpenJDK 21's
    `ProcessHandleImpl_destroy0`, `isAlive0` reads the start time and `kill` follows. A member that exits,
    and whose pid the OS hands to a new process between those two calls, is signalled in the new process's
    place. The window is the time between two adjacent native calls. The pid space would have to wrap onto
    that pid inside it. Where neither start time can be read, the JDK signals with no check, as `kill`
    would. Closing the window needs a pidfd (Linux 5.3 or later), which the JDK does not expose.

## Testing

### New tests

Tests that take 100 ms or more, waiting out the ownership margin or a grace period, are in the miniforge
project's integration tests, which `bb test:integration` runs in CI. The quick cases stay in the component
tests. The two share helpers through `subprocess.group-fixtures` and `llm.agent-process-fixtures`, which the
project's `:integration` alias puts on its classpath.

1. `subprocess.termination-guard-test` calls the checks as pure functions and sends no signal. It covers
   every refusal, member filtering (pid 1, this process, other groups) and the `ps` listing. Every pid
   comes from this process, its oldest ancestor or a child the test starts.
2. `subprocess.termination-group-test` (cases 3 to 5) and the project's
   `subprocess.termination-group-integration-test` (cases 1, 2 and 6) use only children the test starts,
   through the same launcher the llm client uses. No pid is written by hand; each is read from a child's
   output.
   1. A leader in its own session starts a child that ignores SIGTERM and a detached grandchild, and
      exits 0: `stop-group!` stops both, the child by SIGKILL (`{:stopped? true :members 2}`). The leader
      exits only once both started more than the ownership margin ago, by their own start times, as
      after an agent that ran a while; the llm tests that reach a real group stop wait the same way.
   2. A leader in its own session starts a child through the session launcher, so it leads a session and
      group of its own, and a child that stays in its group, then exits: `stop-group!` stops the one
      member (`{:stopped? true :members 1}`), and the child that left the group keeps running, unsignalled.
   3. A live leader is refused as `:leader-alive` and keeps running.
   4. A process started without a session of its own exits, leaving a child in this process's group:
      there are no members, and the child keeps running.
   5. `stop-group!` with no leader is refused as `:no-leader`, and with pid 0 as `:not-a-group`, before the
      pid is looked up. 0 is the one pid written by hand in these tests: the request for this case asked
      for 0 or below through `stop-group!`, and 0 is the least risky value; no negative value appears.
   6. A second listing that is empty, or lacks this process, injected with `with-redefs`: refused as
      `:unlisted`, and the members keep running.
   7. `termination-guard-test/an-unwritable-temp-dir-gives-no-listing-test`: with a read-only directory
      (skipped when running as root, which can still write there) and a missing one passed in, the listing
      is nil.
   8. `termination-guard-test/interrupted-listing-test`: with this thread interrupted, the listing is nil and
      the interrupt is set again. That the ps is stopped is not asserted: `ps -A` exits within milliseconds
      on its own, so the check would pass either way. The JDK's timed `waitFor` returns true, and does not
      throw, when the process has already exited, even with the interrupt set; checked on JDK 21.0.6.
      `ps-column` therefore also gives nil when the interrupt is set as the wait returns. Without that, this
      test's result would depend on whether ps had exited before `waitFor` was called.
3. Items 3 to 6 are in the project's `llm.agent-process-exit-integration-test`.
   `test-an-exited-agent-leaves-nothing-in-its-group` starts a stub agent
   through `agent-processes/start!`. The stub starts a child and a detached grandchild that holds its
   stdout, then exits 0. Both are stopped, and its stdout reaches EOF.
4. `test-the-exit-stop-waits-for-a-group-stop-in-progress`: a stub agent exits,
   leaving a child that ignores SIGTERM, so its group stop runs for the grace period. The exit hook's wait
   returns only after both processes are gone.
5. `test-the-exit-stop-waits-for-a-group-stop-not-yet-begun`: a stub agent exits and leaves the registry
   while its exit callback is held back. The exit hook's wait is still waiting after 500 ms, and returns
   before its bound once the callback runs. `stop-group!` is stubbed with a refusal, so no signal is sent.
6. `test-the-exit-stop-waits-for-a-group-stop-whose-thread-has-not-started`: a stop is enrolled and its
   thread held from starting. The wait runs to its bound; once the thread runs, the stop is delivered and
   leaves the pending set. `stop-group!` is stubbed.
7. `llm.agent-process-exit-test/test-a-failed-launch-leaves-no-stop-pending`: a launch the closed registry
   refuses throws `:anomalies/interrupted` and leaves no stop pending.
8. `subprocess.termination-guard-test/ownership-test` calls `stop-group!` with both listings, the leader's
   pid lookup and the member handles stubbed; the stub handles record signals and reach no process. The
   configured margin is at least 1 s. A member that started at least the margin before the exit, exactly at
   that boundary included, gives ownership and every member is signalled. A member 1 ms inside the margin,
   one that started at the exit, only late members, a member with no start time beside a late one, or a
   leader with no `:exited` give `:ownership-unknown`, and nothing is signalled.
9. `termination-guard-test/session-test`, stubbed the same way, with the session listing stubbed too:
   every member in the leader's recorded session is stopped; a member in another session, even one that
   started before the exit, or a live one missing from the session listing gives `:session-mismatch`; a
   member whose handle is dead by the session listing, missing from it or with its pid in another session,
   is not checked, and the live members are stopped; with no session ids in the listing and none recorded
   the start-time check alone decides; a recorded session with a listing that gives no ids, or the reverse,
   gives `:session-unknown`. Nothing is signalled on a refusal.
   `process-sessions-test`: a listing that gives this process a session id above 0 is kept; one that gives
   0, none, or no listing is nil. `group-leader-session-test`, with the session listing stubbed: a session
   id that is never the leader's pid leaves `:session` out after 5 listings, and that leader's stop is
   refused as `:session-unknown`, even for a member in the session that was read; the pid read on the third
   listing is kept; with no session ids, one listing and no `:session`. `group-leader-start-before-listing-test`:
   a handle that has no start time once the stubbed listing has run keeps the one read before it.
   `termination-group-integration-test/an-exited-leaders-group-is-stopped-test` also checks that where ps
   gives session ids, the real leader's `:session` is its own pid.
10. `subprocess.config-test/load-termination-config-test`: the margin loads as 1000 ms and as the default
    when the key is left out; 999, 0 and a string throw at load. The listing timeout loads as given and as
    the default when left out; 0, -1 and a string throw at load. The shipped file gives 2000 and 10000.
11. `llm.agent-process-exit-test/test-the-exit-stop-slack-comes-from-the-client-defaults`: the shipped
    client defaults give a slack of 1000 ms; `SlackMs` refuses -1, 1.5, a string and nil, and accepts 0, 1000
    and 60000.

### Counts

1. `poly test brick:subprocess brick:llm`: 993 tests, 5547 assertions, 1 failure. The failure is in
   `llm.network-probe-proxy-test`, which this PR does not touch: a probe through a local proxy read
   `:unreachable` while two test JVMs ran at once. Run alone, it passed 3 times in 3.
2. The project's two integration namespaces, run with the `:test` and `:integration` aliases: 7 tests,
   32 assertions, 0 failures.

### Mutants

The guard mutants edit pure checks in `termination.clj` and run only `termination-guard-test`, which sends
no signal. There are 13: each refusal in `group-refusal` removed in turn, pid 1, this process and other groups
let into `group-members`, the `ps` columns swapped, and the listing's `IOException` catch removed, so a
temp file that cannot be made throws. All 13 were killed. A thirteenth showed that a separate
check for a missing listing was redundant, since a missing listing also lacks this process; that check was
removed.

The ownership, margin and session checks have 9 mutants: the ownership check is dropped; the margin is
ignored in `ownership-shown?`; the schema takes a margin below 1000 ms; the session check is dropped; a
recorded session with a listing that gives no session ids counts as a match; `process-sessions` keeps a
listing that gives this process no session id; `group-leader` keeps the last session id read when none
was its pid; `group-leader` reads the start time after the session listing; and the session check counts
members whose handle is dead. Their tests stub every lookup and handle, or only load config, so they ran
here. All 9 were killed. An earlier mutant that set the margin in `termination.edn` to 0 now fails at load,
which the schema mutant covers.

The handoff mutants edit code that sends no signal, and their tests stub `stop-group!`, so they ran here.
There are 4, all killed: the wait drops a pending stop it cannot join (the reported bug), the stop is enrolled
at exit instead of at launch (the other reported bug), a failed launch leaves its stop pending, and the wait
returns at once.

The 8 mutants of code that sends signals ran in a podman container, never on the host: no network, a copy of
the checkout and the Maven and git caches mounted read-only, and the container's own pid namespace, so a
signal could reach only the container's processes. The container ran with `--init`, a reaping pid 1 (Known
Limit 11). Without it, 4 real-process tests fail on the unmutated code. The baseline at f69846c49 passed 28
tests and 118 assertions in `termination-group-test`, `termination-guard-test`,
`termination-group-integration-test`, `agent-process-exit-test` and `agent-process-exit-integration-test`.
Each mutant was applied to the copy, checked to have landed, run, and its file restored byte for byte from the
checkout. All 8 were killed:

1. `stop-group!` ignores the refusal and signals anyway: `a-live-leader-is-refused-test` and
   `a-leader-without-a-group-pid-is-refused-test`.
2. `stop-group!` reuses the first listing instead of listing again:
   `a-second-listing-without-this-process-is-refused-test`.
3. `signal-handles!` signals a handle looked up again by pid, losing the start-time check: `ownership-test`
   and `session-test`, whose stub handles record every signal and get none.
4. `stop-group!` sends no SIGKILL after the grace period: `an-exited-leaders-group-is-stopped-test` and
   `test-the-exit-stop-waits-for-a-group-stop-in-progress`.
5. `signal-handles!` signals handles that are no longer alive: `ownership-test` and `session-test`, which see
   a SIGKILL after the stub died at SIGTERM.
6. `agent-processes/start!` adds no exit callback: `test-an-exited-agent-leaves-nothing-in-its-group`,
   `test-the-exit-stop-waits-for-a-group-stop-in-progress` and
   `test-the-exit-stop-waits-for-a-group-stop-not-yet-begun`.
7. `stop-group!` reads the leader's state before checking its pid:
   `a-leader-without-a-group-pid-is-refused-test` throws.
8. `stop-group!` checks the second listing only for nil:
   `a-second-listing-without-this-process-is-refused-test`.

An earlier version of this doc predicted from the tests that 2, 3 and 5 would survive. The run showed
otherwise: the injected second listing catches 2, and the recording stub handles catch 3 and 5.

## Related Issues/PRs

1. The failure paths' tree stop: `subprocess/stop-tree!` and `llm-client.subprocess/destroy-process-tree!`.
2. The exit hook that stops every registered agent: `llm-client.process-registry`.

## Checklist

1. [x] Apache header and `^{:stratum N}` metadata on every changed Clojure file.
2. [x] Results returned as data; no new throws.
3. [x] Tests use only children they start; no literal or fake pid.
4. [x] No signal-path mutant run on the host.
5. [x] Process start unchanged.
