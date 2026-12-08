<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(subprocess): run one command to its end under a deadline

## Layer

Foundations (infrastructure utility). First of three stacked PRs for dogfood
finding 56.

## Overview

Adds `subprocess/run-bounded`. It runs one command to its end under a
deadline over the whole call. Both output streams are drained under a byte
limit. When the call ends any way other than a clean exit, the whole
process tree is stopped. The ending is returned as data:

- `{:outcome :exited :exit n :out s :err s}`
- `{:outcome :timed-out | :overflowed | :interrupted :out s :err s}`
- `{:outcome :not-started}` when the program or directory does not exist

It composes the two pieces the component already has: `drain-stream`
(bounded capture) and `stop-tree!` (stopping a child and its descendants).

## Motivation

Dogfood finding 56: task worktrees commit hook-free on purpose, so the
repository's pre-commit stratum-lint never runs on agent commits. In run 15
an over-budget namespace (SL003) passed the implement gates and four verify
rounds, and only the reviewer caught it. The follow-up PR adds a `:repo-lint`
gate that runs a linter the repository declares. On the host, that gate
needs to run a command that may hang or flood its output without holding
the phase or growing the heap. `run-bounded` is that primitive.

It lives in `subprocess` because the component already owns bounded capture
and process-tree termination. Other bounded runners (verify's test run, the
Kubernetes process boundary, the worktree executor) do the same composition
by hand. Moving them onto this function is follow-up work, not part of this
PR.

## Changes in Detail

1. `subprocess/run.clj` (new):
   - `started` starts the argv in `:dir`, or in this process's directory
     when `:dir` is nil. It closes stdin at once, so a command that reads
     input sees end-of-file instead of waiting out the deadline. An
     `IOException` at start (no such program or directory) is
     `:not-started`.
   - `ending` waits for the process and both drains against one deadline,
     then decides. A limit passed at any point reads as `:overflowed`, even
     when the overflow stop outlived the deadline.
   - `outcome` forces the call's one stop of the tree, gives the drains one
     grace to read what the stopped tree left, and cancels them without
     waiting on their streams, for every ending but `:exited`. It sets the
     interrupt flag again on `:interrupted`.
   - `run-bounded` computes the deadline before starting anything, so a call
     without `:timeout-ms` throws before there is a process to leave
     running. It holds the stop as a `delay` that an overflowing drain and
     `outcome` share. A stop a drain began is waited out, not run a second
     time. Once the process has died, its descendants can no longer be
     listed, so a second stop would signal nothing while the first is
     still waiting on a descendant that ignores SIGTERM. The call returns
     only once the stop has ended.
2. `subprocess/capture.clj`: `drain-until-exit`, a drain that never waits
   inside a read. It reads what `available()` reports, else pauses 10 ms,
   and ends once the process has exited with nothing left. A drain blocked
   in a pipe read cannot be ended: closing the stream and cancelling the
   future leave it waiting. It also holds the stream's lock, so the JDK's
   process reaper, which closes the pipe at the exit, blocks behind it. A
   worker the process left therefore kept two drain threads, the reaper and
   the capture buffers alive until it exited. With no read waiting, the
   reaper closes the pipe at the exit: the worker's later output is not
   read, and the call ends with the process. `await-drains!` waits for
   drains under one deadline on the monotonic clock; `outcome` uses it so
   an interrupted or timed-out call keeps what the stopped tree left in the
   pipes. `cancel-poll!` cancels a drain without closing its stream, which
   the drain closes itself as it ends. At the exit the reaper holds each
   stream while it reads what is left in the pipe, and a close from the
   calling thread would wait out that hold. `drain-stream` keeps its
   blocking reads for its other callers (the dag-executor runtimes), which
   share the blocked-read limit.
3. `subprocess/interface.clj`: `run-bounded` pass-through and docstring.

## Testing Plan

Both test files run real child processes. They are split by runtime, as
`frameworks/polylith` (dewey 310) requires: under 100 ms in the component,
100 ms or more in the `miniforge` project's integration suite.

`components/subprocess/test/.../run_test.clj` (each case under 70 ms over
10 runs):

- exit 3 with text on both streams reaches `:exited` with both texts.
- `cat` ends on the closed stdin.
- `yes` with a 64-byte limit is `:overflowed`, with the head kept.
- A missing program and a missing directory are each `:not-started`.
- No `:dir` runs in the JVM's directory.
- No `:timeout-ms` throws, and no `sleep 6011` is among the JVM's live
  children afterwards. Starting the process before the deadline fails it.
- An interrupt while the child runs returns `:interrupted` with what the
  child printed first, keeps the interrupt flag set, and leaves the child
  dead. It is synchronized on a pid file the child writes, with a spin
  wait rather than a sleep (`testing/standards`, dewey 400).
- A process that exits while a worker it left holds stdout is `:exited`
  with what the process printed.

`projects/miniforge/test/.../run_bounded_integration_test.clj` (`bb
test:integration`):

- `sleep 600` with a 300 ms deadline is `:timed-out` well within 10 s.
- A worker left holding both streams, which writes past the limit 1 s
  later, gives `:exited` with the process's own output. No drain thread is
  left waiting in a read after the call.
- A worker that passes the limit and ignores SIGTERM, under a 1 s deadline
  and a 2 s grace, is `:overflowed` and dead when the call returns.
- A process that exits while every call on its streams waits (a stand-in
  for the reaper's hold) is `:timed-out` at its 300 ms deadline plus a
  100 ms grace, about 400 ms in all.

Several cases failed before their fixes:

- No `:dir` returned `:not-started`.
- No `:timeout-ms` started the process before throwing, which left an
  orphaned `sleep 30` during the probe.
- The SIGTERM-ignoring worker was still alive when the call returned, while
  `outcome` ran a second stop of its own instead of waiting out the
  overflow's.
- The lingering worker failed all three of its checks on the blocking
  drain: `:overflowed` at the deadline, the worker's bytes in `:out`, and
  one more thread waiting in a read after the call.
- With the streams held, the call was still waiting at 3 s, in
  `cancel-drain!`'s close of the stream.

`clj-kondo` and stratum-lint are clean on the changed files.

## Known Limits

The stopped tree is the process plus the processes `stop-tree!` can list as
its descendants. A worker that the process leaves running after it exits is
re-parented, so `stop-tree!` cannot reach it. The JDK closes the pipes at
the exit, which sends SIGPIPE to such a worker when it writes. A worker
that never writes outlives the call, but nothing of the call waits on it.
Owning the whole group would need a process group or session per call.
The JVM has no portable API for that, and `stop-tree!` already has the
same limit for its other callers.

`stop-tree!` lists the descendants once, when the stop begins. A child the
process starts during the SIGTERM grace is not signalled. Before the stop
was shared, a second stop at the deadline could reach such a child, but
only when the deadline fell inside that grace. Re-listing before SIGKILL
would be a change to `stop-tree!` for every caller, not to this function.

At the exit the JDK's process reaper reads what is left in each pipe while
holding the stream, and keeps reading for as long as the pipe is not
empty, keeping what it reads in memory. A worker that floods a pipe across
the exit keeps it reading. The call does not wait on that: a stream still
held at the deadline ends the call as `:timed-out`, and the drain thread
waits behind the reaper until the flood stops. Locally, with 4 to 32
workers flooding stdout across the exit, every call was `:exited`, the
longest after 899 ms. The hold is the JDK's own; any capture over its
process pipes has it.

## Deployment Plan

No caller in this PR. It ships with the next PR, which adds the
`:repo-lint` gate.

## Related Issues/PRs

- Dogfood finding 56 (run 15 of `work/n08-privacy-retention.spec.edn`).
- Next: `feat(gate): :repo-lint runs the linters a repository declares` (the
  gate component), then `feat(implement): gate implement attempts on the
  repository's declared linters` (wiring, acceptance test, work spec).

## Checklist

- [x] Tests with code
- [x] Apache header
- [x] Layer budget (stratum-lint clean)
- [x] Under commit and PR budgets
