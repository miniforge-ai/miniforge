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
2. `stop-recorded!` stops the process that a pid and a start time name, with its descendants. It signals nothing when
   the pid now belongs to another process.
3. Two start times up to 2 seconds apart count as the same. On Linux the JDK derives a start time from the boot time,
   which moves when the clock is corrected. The limit is the existing `:subprocess/ownership-margin-ms`.
4. `run-bounded` says `:left-running? true` when its stop did not end the whole tree. Before, it did not tell.
5. The helpers that signal handles and wait for them moved from `termination.clj` to `handles.clj`.

## Known limits

1. A process that outlives the recorded one is out of reach, since it is no longer its descendant.
2. After a clock correction of more than 2 seconds on Linux, a recorded process counts as gone although it runs.

## Testing Plan

1. `recorded-test` (new), with real processes:
   1. A command does not run before its process is recorded, and never runs when the record is refused or throws.
   2. A recorded process is stopped with the one it started, and a second stop finds nothing to do.
   3. A process with the same pid and another start time is left alone, as is one whose start time is unknown.
2. The existing tests of `run-bounded`, `stop-tree!` and `stop-group!` are unchanged.

## Related Issues

Part of miniforge-ai/miniforge#2429.
