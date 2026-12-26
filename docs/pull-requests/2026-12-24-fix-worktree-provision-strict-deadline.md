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
at the deadline gets SIGTERM, then SIGKILL once it has had 200 ms
(`:git-term-grace-ms` in `worktree.edn`) in place of 1 s. git removes
its lock files on SIGTERM, and in tests it exited 11 to 57 ms after
one. Every strict provisioning git takes its options from one helper,
`deadline/git-options`, so each gets that wait, the two submodule calls
included. Both waits are for every process in the stopped tree, not only
the direct child, so a wrapper that exits at once on SIGTERM does not cut
short a descendant git's 200 ms. Before this, one call could end up to about 2 s past the
deadline while holding `worktree-lock`. Every other caller of the
shared runner keeps its current policy.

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
| `runtime/oci_cli/process.clj` | `run-runtime-timed`'s first argument may be `{:timeout-ms n :strict? true}` as well as a number, with an optional `:term-grace-ms` (0 when not given). A strict timed call reads output only until the deadline (`await-output!`'s new strict arity) and stops a running process with `destroy-process-tree-by!`, passing it `:term-grace-ms`. A number, or a map without `:strict?`, behaves as before. |
| `runtime/process.clj` | `settle-drains!` gains a floor arity: the least wait after the exit, `graceful-shutdown-ms` by default, and 0 for a strict call. New `destroy-process-tree-by!`: the wait after SIGTERM is the time left before the deadline, capped at `graceful-shutdown-ms` and at least the floor it is given. The wait after SIGKILL stays `graceful-shutdown-ms`. Both waits are for the whole tree (`:tree`). |
| `runtime/process_shutdown.clj` | `stop!` gains an arity that takes separate SIGTERM and SIGKILL waits and what they wait for: `:child`, the direct child alone, as the 2-arity does, or `:tree`, every descendant snapshotted before SIGTERM too, against the same two deadlines. `wait-once!` waits on a descendant through its `ProcessHandle`'s `onExit`. The 2-arity is unchanged. |
| `worktree.clj` | `run-git` passes its leading options map to `run-runtime-timed` whole, so `:strict?` reaches it. `resolve-branch-sha` takes `run-git`'s options map (BOUND) in place of a timeout. |
| `worktree/deadline.clj` | New `git-options`: a provisioning git's options for a timeout. Under a deadline they add `:strict? true` and `:term-grace-ms` from config; without one they hold only the timeout. `git-bound` replaces `timeout-ms`: `git-options` with the time left, at least 1 ms, or nil without a deadline. `add-git` and the base lookup use it. `timeout-ms` had no other caller. |
| `worktree.edn`, `worktree/config.clj` | New `:git-term-grace-ms 200`, validated with the submodule timeout. `git-term-grace-ms` reads it. The comment names the locks it is for. |
| `worktree/provision.clj` | The base lookup passes `(deadline/git-bound deadline-ms)`. |
| `worktree/submodules.clj` | `submodule update` and `submodule status` take their options from `deadline/git-options`: with a deadline, strict and with the SIGTERM wait; without one, only the configured timeout. |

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
3. A git stopped at the deadline overruns it by the time it takes to
   remove its lock files and exit: 57 ms at most in the trace below,
   and 200 ms at most by config, then SIGKILL. A git that does not exit
   in 200 ms is killed and can still leave a lock. PR #3393 names a
   task-branch ref lock left behind in its error
   (`:worktree-branch-locked`).
4. In a linked worktree, `submodule update --init` writes
   `submodule.<name>.url` and `.active` to the common dir's
   `.git/config`, since provisioning does not set
   `extensions.worktreeConfig`, and clones each submodule's gitdir under
   `.git/worktrees/<id>/modules/`. Measured with git 2.54.0. The
   rollback (`git worktree remove --force`, then `worktree prune`)
   deletes the worktree's admin dir, with those gitdirs and any lock in
   them, but not a `config.lock` left in the common dir. That lock
   blocks every later config write. git holds it only while it writes
   an entry, and its SIGTERM handler removes it as it does a ref or
   index lock, so a stopped `submodule update` gets the same 200 ms. A
   git killed while it holds the lock leaves it; no hook runs during
   that write, so no test holds git there. The project test below holds
   `submodule update` at a ref lock in the submodule's gitdir instead.

### The SIGTERM wait for git

git removes its lock files from a signal handler on SIGTERM, and cannot
on SIGKILL. With no wait after SIGTERM, the SIGKILL can land before the
handler runs. A trace with real git (2.54.0 and 2.48.1) in scratch
repositories held `git worktree add -b` at three points with a hook or
a slow filter, then stopped it three ways. Lock files left, by mode:

1. At the task branch's ref update. SIGTERM then SIGKILL at once:
   `refs/heads/task-x.lock` in the main repository in 1 of 5 runs on
   2.54.0. SIGTERM with a wait: none in 6 runs. SIGKILL alone: the ref
   lock in 6 of 6. That lock blocks the next `-b` for the branch.
2. At the worktree's HEAD update. SIGTERM then SIGKILL at once:
   `worktrees/task-x/HEAD.lock` in 4 of 5 on 2.54.0. With a wait: none.
   SIGKILL alone: every run.
3. During checkout. SIGTERM then SIGKILL at once:
   `worktrees/task-x/index.lock` in 2 of 5 on 2.54.0. With a wait:
   none. SIGKILL alone: every run.

With the wait, git exited 11 to 57 ms after SIGTERM. The 200 ms
setting leaves room above that, and bounds the overrun to a small
fixed number.

### Review fixes

Copilot's review of 0510991e07:

1. Thread 5057270116: `stop!` waited only for the direct child, so a
   wrapper that exited at once on SIGTERM brought the SIGKILL while a
   descendant git could still be removing its locks. On the strict path
   (`destroy-process-tree-by!`) both waits are now for every snapshotted
   descendant too, against the same deadlines. Other callers keep
   waiting for the child alone.
2. Thread 5057270132: the early-exit test could see the shell's exit 0,
   since the JVM may close an inherited pipe when the parent exits
   before the read starts. A new test stalls the read with
   `oci-output-fixtures/stalled-call!` and requires 124 by the bound.
   The real-descendant test now takes 124 or 0, and still requires the
   call to end in under 900 ms. Its name changed with its assertions.

## Testing Plan

Run with a temporary `MINIFORGE_HOME`, with git configured as CI's is,
and with the JVM shown every CPU (`MINIFORGE_JVM_FOCUSED_CPUS=0`),
because the project tests measure time.

1. Component, `worktree-test`:
   1. `test-a-provisioning-bound-is-the-time-left-and-strict`: a deadline
      a minute out gives 1 to 60000 ms, strict. A passed deadline gives
      1 ms. No deadline gives nil.
   2. `test-provisioning-git-under-a-deadline-is-strict-with-the-sigterm-wait`:
      under a deadline, the base lookup, the add and both submodule
      calls carry `:strict? true` and the configured `:term-grace-ms`.
      Without one, the submodule calls carry only `:timeout-ms`, and the
      lookup and the add have no bound. Renamed, since its assertions
      changed.
   The first test also checks `:term-grace-ms` against `worktree.edn`.
   3. `test-bounded-git-delegates-the-deadline-and-argv-to-the-owned-process-runner`
      now expects the options map. Only its expected argv changed, so it
      keeps its name.
2. Project, `strict-deadline-integration-test`, with real processes and
   a 300 ms strict bound:
   1. `test-a-strict-call-with-a-descendant-holding-stdout-ends-by-its-deadline`,
      renamed from `test-a-strict-call-stops-reading-at-its-deadline-after-an-early-exit`:
      a shell that exits at once while its `sleep` holds stdout. The
      call returns 124, or 0 when the pipe closed with the shell, in
      under 900 ms.
   2. `test-a-strict-call-kills-a-child-ignoring-sigterm-at-its-deadline`:
      a shell that ignores SIGTERM. The call returns 124 in under 900 ms,
      and the shell is gone. A call without the strict bound waits 1 s
      after SIGTERM first.
   3. `test-a-provisioning-call-keeps-its-sigterm-wait-for-cleanup`:
      under `git-bound`, a shell that holds a lock file and takes 50 ms
      after SIGTERM to remove it. The call returns 124 and the lock is
      gone.
   4. `test-a-git-stopped-at-a-provisioning-bound-leaves-no-lock`: a real
      `git worktree add -b`, held by a reference-transaction hook with
      the task branch's ref lock taken, past a 1 s `git-bound`. The call
      returns 124 and no `*.lock` is left under `.git`.
   5. `test-a-submodule-update-stopped-at-a-provisioning-bound-leaves-no-lock`:
      a real `submodule update --init --recursive` in a linked worktree,
      held by a reference-transaction hook once a ref update in the
      submodule's gitdir holds its lock, past a 2 s bound from
      `git-options`. The call returns 124 and no `*.lock` is left under
      the common dir's `.git`, the submodule gitdirs included.
   6. `test-a-strict-call-stops-a-stalled-read-at-its-deadline`: a
      command that exits at once, with its read stalled
      (`oci-output-fixtures/stalled-call!`). The call returns 124 in
      under 900 ms. A call without the strict bound reads until 1 s
      after the exit.
   7. `test-a-provisioning-call-keeps-the-sigterm-wait-for-a-descendant`:
      under `git-bound`, a shell that exits at once on SIGTERM, and its
      descendant that holds a lock file and takes 50 ms after SIGTERM to
      remove it. The call returns 124, and the descendant removed the
      lock and wrote its marker. The test signals nothing itself: the
      stop's SIGKILL ends the descendant if its wait is cut short.
3. Component, `process-strict-stop-test` (new):
   `destroy-process-tree-by!` asks `stop!` for the floor after SIGTERM
   once the deadline has passed, 0 with no floor, the graceful wait
   with a minute left, and the time left between the two. New
   `test-a-call-stopped-at-its-deadline-waits-for-every-descendant`: it
   asks for `:tree`. The stub of `stop!` takes the new argument; the
   other tests keep their names.
4. The touched namespaces: `process-strict-stop-test`, `oci-cli-test`, `oci-cli-fake-runtime-test`,
   `oci-output-integration-test`, `deadline-command-integration-test`,
   `worktree-test`, `worktree-locked-entry-test`, `executor-test` and
   `strict-deadline-integration-test`.
5. Source mutants, each must be caught:
   1. The strict drain keeps the 1 s floor
      (`strict-deadline-integration-test`).
   2. The strict stop keeps the full SIGTERM grace
      (`strict-deadline-integration-test`).
   3. `git-bound` without `:strict?` (`worktree-test`).
   4. Submodule calls never strict (`worktree-test`).
   5. `run-git` passes only the timeout (`worktree-test`).
   6. The floor ignored in `destroy-process-tree-by!`
      (`process-strict-stop-test`, `strict-deadline-integration-test`).
   7. `run-runtime-timed` drops `:term-grace-ms`
      (`strict-deadline-integration-test`).
   8. `git-bound` without `:term-grace-ms` (`worktree-test`,
      `strict-deadline-integration-test`).
   9. The submodule calls with their own options map, strict but
      without `:term-grace-ms` (`worktree-test`).
   10. `git-options` without `:term-grace-ms` (`worktree-test`;
       `strict-deadline-integration-test` is run five times with it to
       measure how often the real-git tests catch it).
   11. `stop!` waiting for the child alone under `:tree`
       (`strict-deadline-integration-test`).
   12. `destroy-process-tree-by!` asking for `:child`
       (`process-strict-stop-test`, `strict-deadline-integration-test`).
   13. The strict read keeping the 1 s floor, against the stalled-read
       test (`strict-deadline-integration-test`).
6. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.

Results: the eight namespaces ran 174 tests with 602 assertions, 0
failures and 0 errors. The two project tests take 319 ms and 311 ms;
the three `worktree-test` tests take 1 ms or less. Each source mutant
was caught: the drain floor kept, 1 failed assertion; the SIGTERM grace
kept, 1; `git-bound` without `:strict?`, 4; submodule calls never
strict, 2; `run-git` passing only the timeout, 1. clj-kondo: 0 errors,
0 warnings. `bb lint:stratum-files`: clean.

After the SIGTERM wait for git: the nine namespaces ran 178 tests with
613 assertions, 0 failures and 0 errors. The two new project tests take
383 ms and 1246 ms; the `process-strict-stop-test` tests take 0 ms or
less. Each new mutant was caught: the floor ignored, 2 failed and 0
erred; `run-runtime-timed` dropping `:term-grace-ms`, 1 failed and 0
erred; `git-bound` without `:term-grace-ms`, 4 failed and 0 erred.
clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files`: clean.

After the submodule calls took `git-options`: `worktree-test`,
`worktree-locked-entry-test`, `executor-test` and
`strict-deadline-integration-test` ran 82 tests with 270 assertions, 0
failures and 0 errors. The new project test takes 2809 ms; the renamed
`worktree-test` test takes 3 ms. Each real-git lock test passed 5 of 5
runs. Mutants 9 and 10 were caught by `worktree-test`: the update's own
map, 2 failed; the status's own map, 2 failed; `git-options` without
`:term-grace-ms`, 7 failed. With mutant 10, each real-git lock test
still passed 5 of 5 runs, so they do not catch it; the trace above left
a lock in 1 of 5 such runs. The unit test is what requires the wait.
clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files`: clean.

After Copilot's review of 0510991e07: the twelve namespaces above ran
188 tests and 703 assertions, 0 failures and 0 errors. The new project
tests take 629 ms (descendant's SIGTERM wait) and 313 ms (stalled read);
the new unit test takes under 1 ms. `strict-deadline-integration-test`
passed 3 more runs of its 7 tests. Mutants 11 to 13 were caught: the
child alone under `:tree`, 2 failed; `:child` from
`destroy-process-tree-by!`, 3 failed; the 1 s read floor, 4 failed.
clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files` moved the
stop test's `stop-waits` helper and the new test up one layer, since the
helper reads the file's other helpers; it passes after that.
After that run, the two earlier stop tests take named defs for their
numbers; their assertions are the same.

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
- [x] The SIGTERM wait for git is config data (`worktree.edn`)
