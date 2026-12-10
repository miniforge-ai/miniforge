<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(dag-executor): stop in-environment commands at the caller's deadline

## Overview

`execute!` takes a `:timeout-ms`, but two adapters did not stop the command
it bounds. The Kubernetes adapter ignored it, and waited on `kubectl exec`
with no deadline and no output cap. The OCI adapter stopped the host's
`docker exec` client at the deadline, which leaves the command running in
the container. This PR runs the command under a small supervisor shell in
the environment, which stops it and its children there at the deadline. It
also moves `kubectl exec` onto the deadline-bound transport, which caps
output.

## Motivation

Verify's capsule test run and the `:repo-lint` gate pass a deadline through
`:execution/execute-fn`. A hung command blocked the caller past it on
Kubernetes. On OCI, a timed-out linter or test run kept changing the
checkout after the caller had moved on.

## Changes in Detail

1. `runtime/environment_deadline.clj` (new): the supervisor, a POSIX sh
   script run as `sh -c <script> sh <seconds> <whole-seconds> <argv>`.
   1. It starts the command with `setsid`, when the image has it, so the
      command leads its own process group.
   2. A watchdog sleeps until the deadline, to the millisecond, then sends
      TERM to that group, and KILL two seconds later. Where the image's
      `sleep` takes no fractions, it fails at once, and the watchdog sleeps
      the deadline rounded up to whole seconds instead. The deadline is
      written in ASCII digits whatever the JVM's default locale. Under
      `ar-EG` the default gave `٠.٣٠٠`, which `sleep` rejects.
   3. A command the watchdog stopped exits 124, the timeout code. The
      supervisor learns this from the watchdog's exit status, so it writes
      no files and needs no writable `$TMPDIR`.
   4. A command that exits first keeps its own exit status and output. The
      supervisor then kills what is left of its process group, so a
      background job it started cannot run on past the deadline.
   5. When the command finishes first, the supervisor sends TERM to the
      watchdog. The watchdog's trap stops its sleep with KILL and waits for
      it. It names the sleep by `$!`, which the shell sets as the sleep
      forks, before any trap can run.
   6. A TERM to a sleep that is still forking can be lost, so the trap uses
      KILL. The previous script sent TERM by a variable set after the fork.
      It left the sleep running on over a third of fast commands. On about 1
      in 50 it held a finished command until its deadline, then reported a
      timeout.
   7. The wait also reaps the sleep, so a container whose PID 1 reaps
      nothing (the default `sleep infinity`) is left no zombie.
   8. bash ignores a TERM that arrives while its `trap` builtin is setting
      the handler. So the watchdog checks, right after setting its trap,
      that the command is still running, and exits if not. The supervisor
      sends TERM only after it has reaped the command, so a TERM lost
      during `trap` is caught by that check. The test used macOS's
      `/bin/sh` (bash 3.2) and a `sleep` slow to start. There, 4 of 800
      fast commands waited for the deadline without the check, and none
      with it.
   9. Once the command has started, the supervisor's own stderr goes to
      `/dev/null`. A notice of a stopped job cannot reach the command's
      stderr, whenever the shell prints it. The command, started first,
      keeps the caller's stderr.
   10. `host-timeout-ms` bounds the host's CLI ten seconds past the
       deadline, so the supervisor normally ends the call.
2. OCI `exec-in-container` runs every bounded command under the supervisor.
   Its default deadline (five minutes) is unchanged, and `:timeout-ms nil`
   still means no deadline.
3. `kubernetes_exec.clj` (new) replaces `exec-in-pod` in `kubernetes.clj`.
   It runs the supervisor in the Pod when the caller sets `:timeout-ms`, and
   runs `kubectl exec` through `deadline-command/run!`. That transport caps
   each stream at the subprocess capture limit (64 MiB). A call with no
   deadline gets a one-week host bound, which the transport needs.
4. A call the transport ends says why on stderr: four new
   `:kubernetes/exec-*` messages.
5. `kubernetes-client/executable` is public, for the new namespace.

## Testing Plan

1. `environment_deadline_test.clj` (dag-executor) pins the argv each
   adapter starts, and the deadline's digits under `ar-EG`. These tests run
   in milliseconds. The locale test fails against the previous format.
2. `environment_deadline_integration_test.clj` (projects/miniforge) runs
   the supervisor on the host's `sh`. Each test takes up to a few seconds,
   so it sits with the other project integration tests. Stand-in `docker`
   and `kubectl` scripts run the environment's argv locally. Where the host
   has no `setsid` (macOS), a Perl stand-in takes its place.
   1. A command whose child ignores TERM is stopped with that child, and
      exits 124 well before the host bound. Covered for the supervisor alone,
      for OCI exec and for Kubernetes exec.
   2. A command that finishes keeps its exit status, stdout and stderr.
   3. A command that exits first takes its background job with it.
   4. The deadline holds with an unwritable `$TMPDIR`.
   5. Kubernetes exec output past the capture limit ends the call with exit
      141 and says why.
   6. 100 fast commands in a row all exit 0 and print no job notice.
   7. Every sleep those 100 watchdogs started has stopped. A stand-in
      `sleep` records each pid. Each command sleeps 0 to 9 ms, so most
      watchdogs have started their sleep when the TERM comes.
   8. A 300 ms deadline stops a command before the file write it makes at
      0.6 s.
   9. Where `sleep` takes no fractions, the same command finishes: its
      deadline rounds up to one second instead of firing at once.
   10. No test pins the reaping in item 1.7. A stand-in `sleep` stopped
       with KILL cannot record that it was reaped.
3. Mutations, each run once against the integration test:
   1. Caught, seven:
      1. no supervisor in OCI exec;
      2. no supervisor in Kubernetes exec;
      3. no KILL step;
      4. `kubectl exec` through uncapped `shell/sh`;
      5. the supervisor's stderr kept;
      6. a whole-second sleep in place of the millisecond deadline;
      7. no whole-second fallback for a `sleep` that takes no fractions.
   2. Not caught, three:
      1. TERM in place of KILL in the watchdog's trap;
      2. naming the sleep by a variable set after the fork;
      3. no `kill -0` check after the trap.

      Each reopens a race measured with separate stress runs (items
      1.6 and 1.8). The suite's 100 runs per test did not reach any of the
      three in this run.
4. The full dag-executor suite passes (580 tests, 2500 assertions), and so
   does the integration test, twice in a row (12 tests, 35 assertions).

## Deployment Plan

Every OCI exec now needs `sh` in the image, even when the command is an
argv. The packaged task-runner images (Alpine, Temurin) have `sh` and
`setsid`. An image without `setsid` still gets the deadline, but only the
command itself is stopped, not its children. An image whose `sleep` takes
no fractions gets the deadline rounded up to whole seconds.

A background job left in a command's process group no longer outlives the
command. A process that starts its own session (`setsid`, most daemons)
is not in that group and is not affected. No capsule caller starts
background jobs.

The supervisor counts the deadline from its own start. The time the
runtime CLI takes to start it is not counted, so a command can run that
much past the caller's deadline. The host waits ten seconds past the
deadline. If starting takes more than eight of them, the host returns
before the command is stopped.

## Related Issues/PRs

1. Closes #2713.
2. Found in review of #2700.

## Checklist

- [x] Each adapter stops the command and its children at the deadline
- [x] Kubernetes exec output is capped
- [x] A regression test for each path
