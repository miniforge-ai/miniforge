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

Plain `try` is deliberate: `subprocess` has no slingshot dependency, and these catches name one Java
class each (rule 211's first exemption).

## Testing Plan

1. `projects/miniforge/test/.../stop_tree_integration_test.clj`, against real process trees:
   1. a shell and its child `sleep` that both ignore SIGTERM: killed after the grace period, none
      left alive;
   2. a parent that obeys SIGTERM with a child that ignores it: the child is killed and awaited, and
      the call reports the tree gone. Before the round-1 fix this failed in 3 runs out of 3: the
      forced phase waited only for the already-exited parent;
   3. a process that obeys SIGTERM: exits 143 (128 + SIGTERM) within the grace period;
   4. an interrupted caller: the tree is still stopped and the interrupt survives the call.
2. A brick test: a `Process` proxy with no native handle is signalled directly and reported stopped.
3. Mutation checks: without the SIGKILL pass, the stubborn-tree and interrupt tests fail; without
   restoring the interrupt, the interrupt test fails; waiting only for the parent fails the
   obedient-parent test.
4. clj-kondo and stratum-lint are clean; pre-commit passed on every commit.

## Deployment Plan

Nothing deploys. A new interface function; no existing caller changes.

## Related Issues/PRs

Issue #2507. Needed by PR #2582, which will run kubectl through it.

## Checklist

- [x] `stop-tree!` with integration and brick tests
- [x] Gate 1 and gate 2 reviews before the first push
- [x] Copilot round 1: the forced phase now waits for every listed descendant
- [ ] CI green, Copilot threads resolved, squash-merged
