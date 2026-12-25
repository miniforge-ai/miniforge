<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# fix(dag-executor): provisioning's git calls end at the deadline

## Overview

Under a governed run's deadline (N11 §2.2), worktree provisioning's
timed git calls now use a strict bound. The base lookup, `git worktree
add`, `submodule update` and `submodule status` all use it. A strict
call stops reading its output at the deadline. A process still running
at the deadline gets SIGKILL straight after SIGTERM, with no 1 s grace.
Before this, one call could end up to about 2 s past the deadline while
holding `worktree-lock`. Every other caller of the shared runner keeps
its current policy.

## Motivation

Copilot's thread 5055706704 on PR #3352 says that the remaining-time
timeout still lets provisioning overrun the deadline. It asks for a
deadline-strict output and termination policy for the provisioning
calls, leaving other callers' shutdown policy unchanged. The trace in
that thread's reply, and #3352's Known limits, give the two ways a
timed git call (`run-runtime-timed`) overruns:

1. Git exits before the deadline while a child keeps stdout or stderr
   open. `settle-drains!` reads until the later of the deadline and 1 s
   after the exit.
2. Git is still running at the deadline. `destroy-process-tree!` sends
   SIGTERM, waits up to 1 s, then sends SIGKILL and waits up to 1 s
   more.

Provisioning holds `worktree-lock` for the whole call, so every other
task's provisioning waits through the overrun as well.

## Changes in Detail

| File | Change |
|------|--------|
| `runtime/oci_cli/process.clj` | `run-runtime-timed`'s first argument may be `{:timeout-ms n :strict? true}` as well as a number. A strict timed call reads output only until the deadline (`await-output!`'s new strict arity) and stops a running process with `destroy-process-tree-by!`. A number, or a map without `:strict?`, behaves as before. |
| `runtime/process.clj` | `settle-drains!` gains a floor arity: the least wait after the exit, `graceful-shutdown-ms` by default, and 0 for a strict call. New `destroy-process-tree-by!`: the wait after SIGTERM is the time left before the deadline, capped at `graceful-shutdown-ms`. The wait after SIGKILL stays `graceful-shutdown-ms`. |
| `runtime/process_shutdown.clj` | `stop!` gains an arity that takes separate SIGTERM and SIGKILL waits. The 2-arity is unchanged. |
| `worktree.clj` | `run-git` passes its leading options map to `run-runtime-timed` whole, so `:strict?` reaches it. `resolve-branch-sha` takes `run-git`'s options map (BOUND) in place of a timeout. |
| `worktree/deadline.clj` | `git-bound` replaces `timeout-ms`: the time left, at least 1 ms, with `:strict? true`, or nil without a deadline. `add-git` and the base lookup use it. `timeout-ms` had no other caller. |
| `worktree/provision.clj` | The base lookup passes `(deadline/git-bound deadline-ms)`. |
| `worktree/submodules.clj` | With a deadline, `submodule update` and `submodule status` are strict. Without one they keep the configured timeout, not strict. |

Every other caller of `run-runtime-timed` passes a number, so it keeps
the 1 s drain floor and the 1 s SIGTERM grace. Those callers are the
container calls in `oci_cli/container.clj`, and `run-runtime`, which
passes no bound. `run-git` with no options map runs untimed, as before.
The cleanup commands are such calls, and they run past the deadline.

### Known limits

1. The wait after SIGKILL is still up to 1 s. A killed process normally
   exits at once. The wait covers one in uninterruptible I/O, so that
   provisioning's cleanup does not run beside a git that is still alive.
2. The exit wait (`.waitFor`) runs for `timeout-ms` from when `.start`
   returns, while the deadline is fixed before `.start`. So a strict call
   can run past its deadline by the process start time, usually a few
   ms. This PR covers only the drain and stop waits.
3. A git killed with no SIGTERM grace does not remove its lock files.
   After a timeout, provisioning removes the attempt's worktree
   (`remove-attempt!`). PR #3393 names a task-branch ref lock that is
   left behind in its error (`:worktree-branch-locked`).

## Testing Plan

Run with a temporary `MINIFORGE_HOME`, with git configured as CI's is,
and with the JVM shown every CPU (`MINIFORGE_JVM_FOCUSED_CPUS=0`),
because the project tests measure time.

1. Component, `worktree-test`:
   1. `test-a-provisioning-bound-is-the-time-left-and-strict`: a deadline
      a minute out gives 1 to 60000 ms, strict. A passed deadline gives
      1 ms. No deadline gives nil.
   2. `test-provisioning-git-under-a-deadline-is-strict`: under a
      deadline, the base lookup, the add and both submodule calls carry
      `:strict? true`. Without one, the submodule calls carry
      `:strict? false` and the lookup and the add have no bound.
   3. `test-bounded-git-delegates-the-deadline-and-argv-to-the-owned-process-runner`
      now expects the options map. Only its expected argv changed, so it
      keeps its name.
2. Project, `strict-deadline-integration-test`, with real processes and
   a 300 ms strict bound:
   1. `test-a-strict-call-stops-reading-at-its-deadline-after-an-early-exit`:
      a shell that exits at once while its `sleep` holds stdout. The
      call returns 124 in under 900 ms. A call without the strict bound
      reads until 1 s after the exit.
   2. `test-a-strict-call-kills-a-child-ignoring-sigterm-at-its-deadline`:
      a shell that ignores SIGTERM. The call returns 124 in under 900 ms,
      and the shell is gone. A call without the strict bound waits 1 s
      after SIGTERM first.
3. The touched namespaces: `oci-cli-test`, `oci-cli-fake-runtime-test`,
   `oci-output-integration-test`, `deadline-command-integration-test`,
   `worktree-test`, `worktree-locked-entry-test`, `executor-test` and
   `strict-deadline-integration-test`.
4. Source mutants, each must be caught:
   1. The strict drain keeps the 1 s floor
      (`strict-deadline-integration-test`).
   2. The strict stop keeps the full SIGTERM grace
      (`strict-deadline-integration-test`).
   3. `git-bound` without `:strict?` (`worktree-test`).
   4. Submodule calls never strict (`worktree-test`).
   5. `run-git` passes only the timeout (`worktree-test`).
5. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.

Results: the eight namespaces ran 174 tests with 602 assertions, 0
failures and 0 errors. The two project tests take 319 ms and 311 ms;
the three `worktree-test` tests take 1 ms or less. Each source mutant
was caught: the drain floor kept, 1 failed assertion; the SIGTERM grace
kept, 1; `git-bound` without `:strict?`, 4; submodule calls never
strict, 2; `run-git` passing only the timeout, 1. clj-kondo: 0 errors,
0 warnings. `bb lint:stratum-files`: clean.

## Deployment Plan

None. A governed run's provisioning ends closer to its deadline. Local
runs have no deadline and are unchanged.

## Related Issues/PRs

1. PR #3352 (base): bounds provisioning by the run's deadline. This PR
   answers its thread 5055706704.
2. PR #3364: adds a 2-arity `destroy-process-tree!` with one grace for
   both waits. Whichever merges second keeps both functions.
3. PR #3393: fails provisioning closed when the base does not resolve.
   It names a task-branch ref lock that a killed git left behind.
4. N11 §2.2: the governed run's deadline.

## Checklist

- [x] Strict policy only for provisioning's calls; other callers unchanged
- [x] Component and project tests, with mutants
- [x] Tests of 100 ms or more under `projects/miniforge/test`
- [x] Apache header on the new Clojure file
- [x] No new user-facing text
