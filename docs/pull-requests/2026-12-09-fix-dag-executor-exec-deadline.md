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
   script run as `sh -c <script> sh <seconds> <argv>`.
   1. It starts the command with `setsid`, when the image has it, so the
      command leads its own process group.
   2. A watchdog sleeps until the deadline, then sends TERM to that group,
      and KILL two seconds later.
   3. A command the watchdog stopped exits 124, the timeout code. The
      supervisor learns this from the watchdog's exit status, so it writes
      no files and needs no writable `$TMPDIR`.
   4. A command that exits first keeps its own exit status and output. The
      supervisor then kills what is left of its process group, so a
      background job it started cannot run on past the deadline.
   5. The watchdog waits for the sleep it kills. A container whose PID 1
      reaps nothing (the default `sleep infinity`) is left no zombie.
   6. Both of the supervisor's waits drop the shell's notice of a stopped
      job. A fast command can finish before the watchdog sets its trap,
      and the notice would otherwise land in the command's stderr.
   7. `host-timeout-ms` bounds the host's CLI ten seconds past the deadline,
      so the supervisor normally ends the call.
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
   adapter starts. These tests run in milliseconds.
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
   6. 100 fast commands in a row print no job notice; the previous script
      printed one on about half.
   7. The watchdog's `sleep` still has the watchdog as its parent when it
      exits. A stand-in `sleep` records its parent at start and at exit.
3. Seven mutations each fail a test:
   1. no supervisor in OCI exec;
   2. no supervisor in Kubernetes exec;
   3. no KILL step;
   4. the supervisor's job notice kept;
   5. `kubectl exec` through uncapped `shell/sh`;
   6. the first version's supervisor, which used a marker file and left a
      finished command's background jobs running;
   7. the second version's, which left the killed sleep unreaped and kept
      one job notice.
4. The full dag-executor suite passes (580 tests, 2499 assertions), and so
   does the integration test (10 tests, 30 assertions).

## Deployment Plan

Every OCI exec now needs `sh` in the image, even when the command is an
argv. The packaged task-runner images (Alpine, Temurin) have `sh` and
`setsid`. An image without `setsid` still gets the deadline, but only the
command itself is stopped, not its children.

A background job left in a command's process group no longer outlives the
command. A process that starts its own session (`setsid`, most daemons)
is not in that group and is not affected. No capsule caller starts
background jobs.

## Related Issues/PRs

1. Closes #2713.
2. Found in review of #2700.

## Checklist

- [x] Each adapter stops the command and its children at the deadline
- [x] Kubernetes exec output is capped
- [x] A regression test for each path
