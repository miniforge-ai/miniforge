<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: a command that a later process can still stop

## Layer

The `subprocess` component. Nothing calls the new parts yet.

## Overview

`run-bounded` stops a command with everything it started when its caller is interrupted or its time is up. When the
whole JVM dies, the command goes on, and nobody knows its pid. A caller can now write the pid down before the command
runs, and a later JVM can stop it.

## Motivation

A cancelled pipeline run must leave no process behind, also when the process that owned the run was killed
(miniforge-ai/miniforge#2429). The next owner has only what is on disk.

## Changes in Detail

1. `run-bounded` takes `:record!`, a function that gets the pid and the start time of the process. The command runs
   only once that function returned true.
   1. Until then `/bin/sh` holds the command and waits for one line on its stdin. It then becomes the command with
      `exec`, so the pid and the start time stay the same.
   2. When the JVM dies before it wrote that line, the stdin ends and the shell exits. So no command runs that was not
      written down.
   3. A held command that is not there exits 127, as a shell says it, instead of `:not-started`.
   4. `:record!` runs on the calling thread, and `:timeout-ms` does not cut it short. When it returns true only after
      the deadline, or once the thread was interrupted, the command does not run: the outcome is `:timed-out` or
      `:interrupted`.
2. `stop-recorded!` stops the process that a pid and a start time name, with its descendants. It signals nothing when
   the pid now belongs to another process.
3. Two start times up to 2 seconds apart count as the same. On Linux the JDK derives a start time from the boot time,
   which moves when the clock is corrected. The limit is the existing `:subprocess/ownership-margin-ms`, now refused
   above 5000 ms when the config loads: a larger margin leaves more time in which the pid could be another process's.
   Start times compare by their milliseconds, so a `#inst` read back from EDN as a `Date` works too.
4. `run-bounded` says `:left-running? true` when its stop did not end the whole tree, also when the stop of a held
   shell did not end it. Before, it did not tell.
5. The helpers that signal handles and wait for them moved from `termination.clj` to `handles.clj`.
6. A stop does not wait for the JVM that makes it. The JDK refuses that wait and throws, which ended the stop before
   it killed what ignored SIGTERM. The case arises when the recorded process started the JVM that now stops it. That
   JVM stays, so the result is `:stopped? false`.

## Known limits

1. A process that outlives the recorded one is out of reach, since it is no longer its descendant.
2. After a clock correction of more than 2 seconds on Linux, a recorded process counts as gone although it runs.
3. A pid that the system gives out again within 2 seconds of the recorded start counts as the recorded process. That
   needs every other pid given out first in that time: about 32 000 at Linux's default `pid_max`, threads included,
   and about 100 000 on macOS.
4. A `:record!` that blocks holds `run-bounded` past `:timeout-ms`.

## Testing Plan

1. `recorded-test` (new), with real processes:
   1. A command does not run before its process is recorded, and never runs when the record is refused or throws.
   2. A command recorded only after its deadline, or once the thread was interrupted, never runs.
   3. A stop that leaves the held shell running says so beside `:not-recorded`.
   4. Which pids a stop never looks for, and which start times count as the same.
2. `recorded-integration-test` (new), in `projects/miniforge/test`, since each test takes a stop's grace or a JVM of
   its own:
   1. A recorded process is stopped with the one it started, and a second stop finds nothing to do.
   2. A process with the same pid and another start time is left alone, as is one whose start time is unknown.
   3. A helper JVM is killed while its command is still held: the command never runs.
   4. A helper JVM is killed after its command ran: the command and its child outlive it. This JVM reads the record
      back from the file, where the start time is a `Date`, and stops both.
3. `run-test`: a held command runs in the environment given as `:env`.
4. `config-test`: a margin above 5000 ms is refused when the config loads.
5. `termination-guard-test`: waiting for this JVM's own handle answers "not exited" and throws nothing.
6. The other tests of `run-bounded`, `stop-tree!` and `stop-group!` pass as before.

## Related Issues

Part of miniforge-ai/miniforge#2429.
