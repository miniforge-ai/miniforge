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

The host keeps the supervisor's stdin open and closes it at the caller's
deadline. The supervisor stops the command at that end of input. So the
time the runtime CLI takes to start the supervisor counts against the
deadline.

## Motivation

Verify's capsule test run and the `:repo-lint` gate pass a deadline through
`:execution/execute-fn`. A hung command blocked the caller past it on
Kubernetes. On OCI, a timed-out linter or test run kept changing the
checkout after the caller had moved on.

## Changes in Detail

1. `runtime/environment_deadline.clj` (new): the supervisor, a POSIX sh
   script run as `sh -c <script> sh <seconds> <whole-seconds> <argv>`, with
   the host's stdin.
   1. It starts the command with `setsid`, when the image has it, so the
      command leads its own process group.
   2. A timer sleeps until the deadline, to the millisecond. Where the
      image's `sleep` takes no fractions, a probe at start fails, and the
      timer sleeps the deadline rounded up to whole seconds. The deadline is
      written in ASCII digits whatever the JVM's default locale. Under
      `ar-EG` the default gave `٠.٣٠٠`, which `sleep` rejects.
   3. A `cat` reads the host's stdin and ends at its end. Background jobs
      get `/dev/null` as stdin, so `exec 3<&0` keeps the host's on fd 3.
   4. The timer and the `cat` each run under a background subshell. That
      subshell writes to one pipe the pid it started, then a line when that
      process ends. The command runs in the foreground, under an `sh` that
      writes its own pid to the pipe and then execs the command. Its end goes
      on the pipe too. The pipe's reader acts on the first end.
   5. At the timer's end or the end of input, the reader sends TERM to the
      command's group, and KILL two seconds later. It then exits 124, the
      timeout code. The supervisor writes no files and needs no writable
      `$TMPDIR`.
   6. When the command ends first, the reader kills the timer and the `cat`
      with KILL. It kills what is left of the command's process group, so a
      background job cannot run on past the deadline. It then exits with the
      command's status.
   7. The supervisor waits for the two subshells, and each waits for what
      it started. So a container whose PID 1 reaps nothing (the default
      `sleep infinity`) gets no zombie from the supervisor. A child the
      command leaves behind still goes to PID 1 when the stop orphans it.
      Runs under podman and kind left no other zombie.
   8. No shell in the script sets a trap. An earlier version of this PR
      stopped each watchdog with TERM and a trap. bash can hold a trapped
      signal that lands as it starts `wait` until that wait ends. On macOS's
      `/bin/sh` (bash 3.2), 1 in 20 to 1 in 100 fast commands then waited
      out their whole deadline. The new script had none in 1,000 runs.
   9. The command runs in the foreground because a background job starts
      with INT and QUIT ignored. Started in the background, a test run or
      linter would ignore an INT, and could exit 0. Under the earlier
      versions of this PR, `kill -INT $$` in the command left it running.
   10. The script sets every variable it reads, so none comes from the
       environment. An `e` in the environment would otherwise have ended
       the call at once, with that value as the status.
   11. The supervisor's own stdout and stderr go to `/dev/null`, so a notice
      of a stopped job cannot reach the command's output. The command keeps
      the caller's stdout and stderr, through fds 4 and 5.
   12. `host-timeout-ms` bounds the host's CLI ten seconds past the
       deadline, so the supervisor normally ends the call.
   13. The end of input normally stops the command. The timer is the
       fallback, where that end never arrives. Under podman and on a local
       kind cluster, killing the CLI also closed the command's stdin.
   14. Before any `kill`, the reader checks each pid it read. An empty,
       non-numeric, 0 or 1 pid makes it exit 125 without signalling. The
       supervisor's own pids are never any of those. `kill -KILL -1` would
       reach every process the user owns. A mutation run of this PR without
       the item 10 reset sent that kill on a development host.
   15. No variable is set on the side of the pipe that starts the command.
       A name the caller exported stays exported when the shell assigns it.
       The command would then see the supervisor's deadline in `d` and `D`,
       and `setsid` in `s`. The timer sets its own in its subshell, and a
       command substitution prints `setsid` when the image has it.
   16. Shell options the caller exported change nothing. Where `sh` is
       bash, it takes the options in an exported `SHELLOPTS`. Under
       errexit, a `kill` whose target had already ended made the supervisor
       exit 1, even after `true`. A failing command stopped the side that
       reports its status, so the supervisor waited for the deadline. Each
       status the script expects to be nonzero is now tested: the command's
       in an `if`, the `wait`s and `kill`s with `|| :`. No option is turned
       off, so the command keeps the options the caller set.
2. OCI `exec-in-container` runs every bounded command under the supervisor.
   Its default deadline (five minutes) is unchanged, and `:timeout-ms nil`
   still means no deadline.
   1. It passes `-i`, and closes the CLI's stdin at the deadline, counted
      from when the call starts.
   2. `run-runtime-process-timed` takes `:close-stdin-at` for this. Past
      it, the CLI is not started, and the result is the timeout's.
   3. `execute!` counts `:timeout-ms` from its own start. With
      `:git-credentials?` and a recorded credential, it first reads the
      container's `GIT_CONFIG_COUNT` with `inspect`. That read now ends at
      the call's deadline, and the command gets what is left. Before, the
      read had its own five-minute bound, and the command then got a fresh
      budget.
   4. `call-deadline` and `budget-ms` live in `environment_deadline.clj`,
      shared by both adapters. `exec-deadline` applies OCI's default.
3. `kubernetes_exec.clj` (new) replaces `exec-in-pod` in `kubernetes.clj`.
   It runs the supervisor in the Pod when the caller sets `:timeout-ms`, and
   runs `kubectl exec` through the deadline-command transport. That
   transport caps each stream at the subprocess capture limit (64 MiB). A
   call with no deadline gets a one-week host bound, which the transport
   needs.
   1. With a deadline it passes `-i` and runs `kubectl` through the new
      `deadline-command/run-held!`. That holds stdin open, writing nothing,
      and closes it at the deadline.
   2. `run-held!` does not start `kubectl` once the deadline has passed.
   3. `run!` and `run-held!` share their admission and error handling
      (`launch!`). `deadline-exchange/run!` now takes the child last.
   4. `execute!` counts `:timeout-ms` from its own start. When the pod is
      not cached, `get-pod-for-job` runs through the same transport, bounded
      by that deadline, and ends as `:pod-timeout` when it passes. The
      command then gets what is left: `exec-in-pod` takes the call's start.
      Without a deadline the lookup stays unbounded, as before.
   5. An interrupted lookup ends as `:pod-interrupted`, as the readiness
      wait does. A failed lookup with empty stderr now reports the
      `:kubernetes/pod-not-found` message, not an empty string.
4. A call the transport ends says why on stderr: four new
   `:kubernetes/exec-*` messages. A pod lookup it ends says so with
   `:kubernetes/pod-lookup-deadline`.
5. `kubernetes-client/executable` is public, for the new namespace.

## Testing Plan

1. `environment_deadline_test.clj` (dag-executor) pins the argv each
   adapter starts, and the deadline's digits under `ar-EG`. These tests run
   in milliseconds. The locale test fails against the previous format. A
   test checks that the script's pid check (item 1.14) comes before its
   first `kill`.
2. `environment_deadline_integration_test.clj` (projects/miniforge) runs
   the supervisor on the host's `sh`. Each test takes up to a few seconds,
   so it sits with the other project integration tests. Stand-in `docker`
   and `kubectl` scripts run the environment's argv locally. Where the host
   has no `setsid` (macOS), a Perl stand-in takes its place. The tests hold
   the supervisor's stdin through `run-held!`, as the adapters do. Most
   hold it past the supervisor's own deadline, so they test that timer.
   1. A command whose child ignores TERM is stopped with that child, and
      exits 124 well before the host bound. Covered for the supervisor alone,
      for OCI exec and for Kubernetes exec.
   2. A command that finishes keeps its exit status, stdout and stderr.
   3. A command that exits first takes its background job with it.
   4. The deadline holds with an unwritable `$TMPDIR`.
   5. Kubernetes exec output past the capture limit ends the call with exit
      141 and says why.
   6. 100 fast commands in a row all exit 0 and print no job notice. Together
      they end before one 30 s deadline, so no run waited it out.
   7. Every sleep and `cat` those runs started has stopped. Stand-ins record
      each pid. Each command sleeps 0 to 9 ms, so most runs have started
      theirs when the command ends.
   8. A 300 ms deadline stops a command before the file write it makes at
      0.6 s.
   9. Where `sleep` takes no fractions, the same command finishes: its
      deadline rounds up to one second instead of firing at once. The
      command's own delay is `/bin/sleep`, so the stand-in `sleep` cannot
      cut it short; its write at 0.6 s shows it ran past 300 ms. Given a
      fraction for both timer arguments, as with no fallback, the command
      is stopped and writes nothing.
   10. No test pins the reaping in item 1.7, because the host's PID 1 reaps
       orphans. It was checked by hand on the final script, in an Alpine
       container under podman and an Alpine pod on kind. Each had
       `sleep infinity` as PID 1.
       1. The command's status and output come through. The deadline, the
          end of input and a killed CLI each stop it.
       2. Commands with no children of their own leave no zombie.
       3. A child the command leaves behind, or one killed along with it,
          stays a zombie under PID 1, as item 1.7 says.
   11. The host closing stdin at 1 s stops a command whose supervisor
       deadline is 30 s.
   12. Neither transport starts its CLI past the caller's deadline.
   13. A stand-in CLI that takes 0.8 s to start the supervisor gets no
       extra time. A 1 s deadline stops the command before its write at
       0.6 s, for OCI exec and for Kubernetes exec.
   14. A command that sends itself INT or QUIT exits 130 or 131, not 0.
   15. Variables named like the script's own, set in the environment,
       change nothing: the deadline still stops the command. They name a
       decoy process the test owns, never pid 0 or 1, and the test checks
       the decoy is still alive.
   16. Those names set by the caller reach the command unchanged: `d`, `D`,
       `s`, and the reader's `c`, `t`, `r`, `e`, `p`, `k` and `v`.
   17. Through the Kubernetes executor, with the pod not cached: a `kubectl`
       that never lists the pod ends the call as `:pod-timeout` within the
       host grace.
   18. Same setup, with the pod found after 2 s of a 3 s deadline: the
       command is stopped before its write at 1.5 s, which a fresh 3 s
       budget would have let through.
   19. Through the OCI executor with a recorded credential: a runtime whose
       `inspect` never answers ends the call at the deadline, within the
       host grace.
   20. Same setup, with `inspect` taking 2 s of a 3 s deadline: the command
       is stopped before its write at 1.5 s.
   21. With bash as `sh` and `SHELLOPTS=errexit:nounset:pipefail` exported:
       `true` exits 0, `exit 3` exits 3, and a command past the deadline
       exits 124.
3. Mutations, each run once against the integration test. Mutations of
   the script ran before the pid check (item 1.14) was added, and were not
   rerun after it.
   1. Caught, script: no KILL step; the supervisor's stderr kept; a
      whole-second timer; no whole-second fallback; the command run in the
      background; the end of input ignored; the earlier trap-based script.
   2. Caught, adapters, on the final code: no supervisor in OCI exec; no
      supervisor in Kubernetes exec; stdin never closed; no launch refusal
      in the transport; no launch refusal in OCI exec.
   3. Caught against an earlier version and not rerun: `kubectl exec`
      through uncapped `shell/sh`.
   4. Caught by hand in a podman container, not by a test: no reaping of
      the subshells. Each round of two calls then left two or three zombie
      `sh` processes. The final script left none.
   5. Not run: the script's variable reset removed. Run on a developer's
      Mac, that mutation sent `kill -KILL -1`, before the pid check
      existed. Mutations of the script now run only in a container.
4. The full dag-executor suite passed on an earlier head (576 tests, 2434
   assertions), and the integration test three runs in a row. On this
   head, the 17 namespaces that cover exec pass (218 tests, 794
   assertions); CI runs the full suite. Items 2.16 to 2.18 fail against
   the head before them. Against the script before item 1.16, with bash as
   `sh`, item 2.21 fails all three checks. Against the OCI adapter before
   item 2.3, items 2.19 and 2.20 fail: the first exits 0 after 60 s, the
   second makes its write.

## Deployment Plan

Every OCI exec now needs `sh` and `cat` in the image, even when the
command is an argv. The packaged task-runner images (Alpine, Temurin) have `sh` and
`setsid`. An image without `setsid` still gets the deadline, but only the
command itself is stopped, not its children. An image whose `sleep` takes
no fractions gets the deadline rounded up to whole seconds.

A background job left in a command's process group no longer outlives the
command. A process that starts its own session (`setsid`, most daemons)
is not in that group and is not affected. No capsule caller starts
background jobs.

The deadline now runs from the start of the adapter call, not from the
supervisor's start. Four cases differ:

1. A launch still in flight at the deadline starts the command. The
   supervisor then finds its input already ended, and stops the command
   at once.
2. If the end of input never reaches the environment, the supervisor's
   own deadline applies, counted from its start. One example is the host
   CLI dying before the deadline. That fallback was this PR's only
   behavior before.
3. A supervisor started with no stdin at all refuses to run. One started
   with `/dev/null` as stdin stops its command at once. Both adapters
   pass `-i`, so neither case arises through them.
4. A remote whose URL carries no credential takes its token from the
   environment, the profile or `gh auth token`. The deadline does not
   bound that lookup; config stops `gh` after 10 s. A lookup that ends
   past the deadline ends the call up to about 10 s late, the host grace,
   and the command is not started.

## Related Issues/PRs

1. Closes #2713.
2. Found in review of #2700.

## Checklist

- [x] Each adapter stops the command and its children at the deadline
- [x] Kubernetes exec output is capped
- [x] A regression test for each path
