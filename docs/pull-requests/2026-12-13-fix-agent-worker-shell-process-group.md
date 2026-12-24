<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: track a native worker's process group without Python

## Overview

Native Claude and Codex workers (#2456, issue #2439) no longer need Python 3.9+ or Linux 6.9+ in
the environment they run in. A POSIX shell, `/proc` and `setsid` are enough to launch a turn, read
its status and cancel it.

## Layer

Adapters. Based on `main`; depends on no open PR.

## Motivation

Linux can give a process-group number to another process once the group that held it has ended. A
status or cancel that trusted the number alone could report a finished turn as running, or stop a
group that is not the turn's. #2456 closed that with `process_group.py`, which runs as
`python3 -I -c` inside the environment and signals through a pidfd (`PIDFD_SIGNAL_PROCESS_GROUP`,
Linux 6.9).

Preflight therefore fails with `cancel-tool-missing` in an image without Python 3.9+ or on an older
kernel. The local `miniforge/task-runner` and `miniforge/task-runner-clojure` images have no
`python3`, so neither can run a native worker.

## Changes in Detail

1. A turn's identity is `<pid>.<start time>`: the wrapper's pid and field 22 of its
   `/proc/<pid>/stat`, in clock ticks since boot. The wrapper records it before it runs the harness
   and prints it to the launch call through its stdout. It ignores PIPE until then, so a launch call
   that died does not stop it. The call keeps the turn's claim when it got the identity, even if the
   harness has deleted the record since, or when the record exists without it. A launch that carries
   a credential, as the governed Codex worker's does, keeps main's path for it: the wrapper reads it
   from its input before it records its identity, and only the harness receives it.
2. The launch line exports the turn's mark, `MINIFORGE_WORKER_TURN=<turn directory>`, and the harness
   and its tools inherit it. The directory is URL-encoded, so the mark holds no whitespace and the
   check can compare environments line by line.
3. Status and cancel share one check, `group-check`. A live member of the group with the wrapper's
   pid as its id counts as the turn's when:
   1. a process with the wrapper's pid still exists and has the recorded start time, or
   2. the wrapper has gone and some live member's environment holds the mark as a whole entry.

   One marked member is enough for the whole group. Linux lets a process join only a group of its own
   session, and does not reuse the number while a member remains, so an unmarked member beside a
   marked one belongs to the turn as well. Requiring the mark on every member would let one tool that
   cleared its environment block every cancel.

   When the wrapper has gone and no live member is marked, the line exits 1: what is left may be such
   a tool, or a later group. It also exits 1 when a process's tasks or a stat cannot be read. Status
   then returns `status-failed` and cancel signals nothing.

   The check reads each thread's stat, since a process whose leading thread ended shows as a zombie in
   its own, and finds no member only when the last allocated pid in `/proc/loadavg` did not change
   meanwhile. It starts no process while the wrapper's pid exists; after that it runs `tr` to split an
   environment into entries, which a shell cannot do alone because it drops the NUL between them.
4. Cancel runs that check and then `kill -TERM -<pid>`.
5. Preflight checks for `setsid` instead of running the Python probe.
6. `process_group.py` is removed. `launch/pid` and the session's process reference hold the new
   identity; a recorded one in the old format is refused as `launch-failed`, marked
   `:call/may-still-run?`. Status and cancel of a session that still holds one exit nonzero before
   they read the process table, so the session is not taken for gone.
   The fake environments in the `job-runner-environment` and `agent-environments` tests now answer
   with that identity, and those in `job-runner-environment` recognise the shell status line.

## What this gives up

1. There is a short gap between the check and the signal. For a cancel to reach another group, the
   turn's whole group must end and Linux must give its number to a new group inside that gap. The
   pidfd signal has no such gap.
2. The identity no longer holds the PID namespace or the boot ID. After a restart, a process with
   the same pid would also need the same start tick to be taken for the wrapper.
3. The wrapper records the harness exit when the harness ends, and no longer waits for the group to
   drain. Status still reports `running` until no live member remains, and reads the exit only then.

A tool that outlives a killed wrapper is now reported as running and can be cancelled through its
mark. With the Python helper it was reported as gone and could not be cancelled.

## Testing Plan

The shell tests start real processes and wait on them, so this change moves them from the
`agent-worker` component to `projects/agent-environments/test`, as
`ai.miniforge.agent-worker.shell-integration-test`. `bb test:integration` runs them, not the
component's brick tests.

1. `shell_integration_test.clj` on Linux, as root and as uid 1000, in a container with dash and bash: 19 tests,
   103 assertions, no failures. They cover a reused number, a tool that outlives its wrapper with and
   without the mark, look-alikes of the mark, a turn directory that holds a newline and a space,
   a launch call killed before its wrapper reports, a record the harness deletes, a launch that
   carries a credential, threads that outlive their leading thread, names that hold a newline, and
   tasks and stats that cannot be read.
2. Each of fourteen changes to the shell lines makes those tests fail: ignoring the start time, ignoring
   the mark, matching it anywhere in an environment, not telling a newline from a NUL, counting an
   unmarked member as none, skipping tasks that cannot be listed, skipping a stat that cannot be read,
   counting a zombie as live, cancelling without the check, not exporting the mark, not encoding it,
   not ignoring PIPE, and keeping the claim by only the identity or only the record. After the merge
   with main's credential path, seven changes to the launch line were run again, among them not
   giving the wrapper the credential, not passing it to the harness and not opening its descriptor.
   Each makes a test fail.
3. Before that merge, the generated lines also ran in busybox and Alpine containers as uid 1000: a completed turn, a
   cancel, a marked and an unmarked survivor, and a reused number. A cancel sent as soon as the
   launch returned ended the turn with 143 in 150 of 150 runs, under busybox and under dash.
4. `native_test.clj` covers the launch output, recorded identities, preflight and the governed
   Codex launch through the fake provider.

Not tested: a real Claude or Codex harness, and a Kubernetes environment.

## Deployment Plan

Nothing deploys. The pilot is opt-in, and no default project depends on it.

## Related Issues/PRs

Issue #2439. Follows #2456.

## Checklist

- [x] Linux shell tests pass as root and as a plain user
- [ ] CI green, Copilot threads resolved, squash-merged
