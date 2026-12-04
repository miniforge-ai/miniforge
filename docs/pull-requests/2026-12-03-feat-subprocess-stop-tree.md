<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(subprocess): stop a process tree, politely then by force

## Overview

Adds `subprocess/stop-tree!`: stop a child process together with every process it started. Its
descendants are listed while it lives; each live one, leaf first, then the process, gets SIGTERM;
after up to a grace period for all of them to exit, every survivor gets SIGKILL, and all get the
same grace again.
It returns whether the process and the listed descendants are gone. An interrupt on the calling
thread never shortens a wait and is set again on return.

API surface class 1: in-process EDN.

## Layer

Foundations: a process primitive in the shared `subprocess` component. Base branch: `main`. Depends
on nothing open.

## Motivation

The Kubernetes environment provider for issue #2507 runs kubectl with a deadline. Copilot's review
of PR #2582 found that its timeout path used `babashka.process/destroy-tree`, which only sends
SIGTERM and neither forces nor waits, so a kubectl wrapper or exec credential plugin that ignores
SIGTERM would outlive the call. Three components already carry their own tree kill (`llm`'s agent
CLI, `dag-executor`'s runtime, the verify phase), each slightly different. A fourth copy would break
the rule that shared logic lives in one component; this puts the graceful-then-forced version in
`subprocess`, next to the bounded capture the same callers use. Moving the existing three onto it is
a follow-up; this PR changes none of them.

## Changes in Detail

1. `subprocess.termination/stop-tree!`, exposed through the interface.
2. Descendants are listed before any signal, because once the parent dies they are re-parented and
   drop out of its list. A `Process` with no native handle, such as a test proxy, has none.
3. The SIGKILL pass runs whether or not the parent exited on SIGTERM, so a descendant that ignored
   SIGTERM is never left behind by a parent that obeyed it.
4. Each phase waits for the process and every listed descendant against one deadline, so a
   descendant that outlives a parent obedient to SIGTERM is still awaited after SIGKILL (Copilot,
   round 1). An `InterruptedException` is recorded and the wait resumes for the time left; the
   interrupt is restored in a `finally`.

5. The process itself is signalled through its `ProcessHandle`, like its descendants, never
   `Process.destroy`. On JDK 21, `destroy` sends the signal and then closes the process's stdin,
   and that close blocks while another thread is stuck writing to a child that does not read.
   With a child ignoring SIGTERM, the stop never reached SIGKILL (Copilot, round 2, on PR #2582):
   reproduced as a call still running after 10 s with the child alive. A `Process` with no native
   handle is still signalled directly.

Plain `try` is deliberate: `subprocess` has no slingshot dependency, and these catches name one Java
class each (rule 211's first exemption).

## Testing Plan

1. `projects/miniforge/test/.../stop_tree_integration_test.clj`, against real process trees:
   1. a shell and its child `sleep` that both ignore SIGTERM: killed after the grace period, none
      left alive;
   2. a parent that obeys SIGTERM with a child that ignores it: the child is killed and awaited, and
      the call reports the tree gone. Before the round-1 fix this failed in 3 runs out of 3: the
      forced phase waited only for the already-exited parent. The child prints its readiness after
      setting its trap, so the polite signal cannot reach it first (Copilot, round 2);
   3. a writer blocked on 4 MiB of stdin to a child that ignores SIGTERM and never reads: the stop
      still sends SIGKILL and returns within the grace periods. The stop starts only once the writer
      thread is parked in `FileOutputStream.writeBytes` holding the stream (Copilot, round 3), so
      the test cannot pass by the stop winning the race;
   4. a process that obeys SIGTERM: exits 143 (128 + SIGTERM) within the grace period;
   5. an interrupted caller: the tree is still stopped and the interrupt survives the call;
   6. a stopping thread interrupted while in its timed wait on a lone process that ignores SIGTERM:
      the full grace period still elapses before SIGKILL, and the interrupt survives (round 3).
2. A brick test: a `Process` proxy with no native handle is signalled directly and reported stopped.
3. Mutation checks: without the SIGKILL pass, the stubborn-tree and interrupt tests fail; without
   restoring the interrupt, the interrupt test fails; waiting only for the parent fails the
   obedient-parent test; signalling the process through `Process.destroy` makes the blocked-writer
   test report a hang; an interrupt that ends a wait early fails the mid-wait interrupt test.
4. clj-kondo and stratum-lint are clean; pre-commit passed on every commit.

## Deployment Plan

Nothing deploys. A new interface function; no existing caller changes.

## Related Issues/PRs

Issue #2507. Needed by PR #2582, which will run kubectl through it.

## Checklist

- [x] `stop-tree!` with integration and brick tests
- [x] Gate 1 and gate 2 reviews before the first push
- [x] Copilot round 1: the forced phase now waits for every listed descendant
- [x] Copilot round 2: readiness printed after the trap; the process signalled through its handle
- [x] Copilot round 3: the writer race made deterministic; an interrupt during a timed wait tested
- [ ] CI green, Copilot threads resolved, squash-merged
