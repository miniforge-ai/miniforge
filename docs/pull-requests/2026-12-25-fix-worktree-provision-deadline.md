<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(dag-executor): end worktree provisioning by the run's deadline

## Overview

A governed run provisions a host worktree before it acquires its
capsule (`workflow.governed-environment/acquire!`). The runner gives
both the same env-config, which in PR #3328 carries the run's deadline as
`:deadline-ms`. The worktree executor ignored it, so provisioning ran to
its end however late it was. This PR makes the worktree executor end
provisioning by `:deadline-ms` when env-config has it:

1. The JVM-wide `worktree-lock` is now a `ReentrantLock`, not a
   monitor. With a deadline, the wait for it is `tryLock` with the time
   left. A cancel interrupts that wait and returns `:exec-interrupted`.
   Without a deadline the wait is `lock`: untimed and not interruptible,
   as the monitor was.
2. The `git rev-parse` that resolves the base, and each
   `git worktree add`, get the time left as their timeout. Past the
   deadline neither runs.
3. The submodule initialization gets the configured 120 s or the time
   left, whichever is less. It does not start once the deadline has
   passed, and a result it returns after the deadline is not accepted.
4. Cleanup is not bounded: the removal and prune after a failed add, and
   the submodule rollback. Before the prune it now runs
   `git worktree unlock` on the path. An add killed before git can clean
   up leaves the worktree's entry locked, and prune skips a locked entry.
   The same removal now also runs when the deadline ends provisioning
   after an add has started, whether the add was cut short or finished.
5. A deadline that passes before or during provisioning returns the
   `:timeout` error with the catalog text `:worktree/deadline-passed`.
   When it ended a step that had failed, that step's error is the
   timeout's `:cause`.

Without `:deadline-ms` nothing changes. On main no caller passes it to a
worktree executor.

## Motivation

Copilot found this on PR #3328 (thread 5054056496). That PR gives a
governed run a deadline and its capsule the same deadline. Provisioning
the host worktree came first and ignored it, through three waits:

1. `provision/create-worktree` and `create-empty-worktree` each took
   `worktree-lock` with `locking`. Every worktree creation in the
   process takes it, including the parallel tasks of a DAG run, so the
   wait grows with the number of tasks ahead.
2. `git worktree add` ran with no timeout, up to three times (branch,
   retry after cleanup, then detached HEAD).
3. Submodule initialization had its own 120 s timeout.

The run still ended with its timeout once provisioning finished,
because the capsule gate in PR #3332 refuses a launch after the deadline.
Until provisioning finished, though, the run held its run-owner lock
past its deadline. N11 §2.2 requires the capsule to enforce the task's
timeout. The worktree is provisioned as part of acquiring that capsule.

### Review fixes

Copilot's review of c0ae6d8ec found four gaps, each traced and fixed:

1. `resolve-branch-sha` ran `git rev-parse` with no timeout while the
   lock was held (thread 5054356752). It now takes a timeout, the time
   left; past the deadline it does not run.
2. `submodule-timeout-ms` cut an expired deadline to 1 ms, so the
   submodules still started and could return success after the
   deadline. One the deadline cut short returned
   `:worktree-submodule-init-failed`, not `:timeout`
   (thread 5054356791). `create-worktree` now checks the deadline
   before the submodules start and after they finish (`by-deadline`).
   Past it, a worktree that was made is removed and the result is
   `:timeout`; a failed step's error becomes its `:cause`.
3. The serialization test slept 20 ms inside the stubbed add, so it
   passed without the lock whenever the second thread came late
   (thread 5054356835). It now uses promises. The first add blocks
   until the second worktree is waiting on the lock, which a stand-in
   lock reports, and the test checks the order of the four add events.
4. When the deadline cut short the retry or the detached add, what
   that add left stayed, because the removal ran only before the
   retry (thread 5054463435). `create-empty-worktree` now runs the
   removal (`remove-attempt!`, the same unbounded `rm -rf`, unlock,
   prune and `branch -D` as before the retry) whenever the deadline
   ends it after an add has started. It removes only the task's own
   directory and branch, as the removal before the retry already did.

Copilot's review of 4cc6b6a9c found two more, each traced and fixed:

1. An interrupted add was retried (thread 5055284097). The timed runner
   returns exit 130 with the thread's interrupt flag set again, and the
   loop treated that as a failed add. It ran the removal, whose
   `run-shell` and `run-git` calls go through `clojure.java.shell/sh`.
   With the flag set, its wait can throw InterruptedException, which
   they catch and return as exit 1, and the flag is then clear. The next
   add started after the cancel. An interrupted add now ends the
   attempts: `cleanup/after-failure!` runs the removal with the flag
   clear, then throws the InterruptedException with the flag set, as
   the submodules' rollback does. A run with no deadline runs its add
   through untimed `run-git`, where an interrupt is caught as exit 1
   with the flag cleared. That is main's behaviour, and this PR leaves
   it.
2. An add that failed before the deadline passed was dropped from the
   timeout (thread 5055284111). The loop returned `:timeout` with no
   `:cause`, and `by-deadline` keeps a `:timeout` as it is. The timeout
   now carries the last failed add's error, `:worktree-create-failed`
   with git's stderr, as its `:cause`.

Copilot's review of a830d754f found two more:

1. A cancelled rev-parse of the base was read as no sha (thread
   5055706729). The timed runner returns exit 130 with the flag set, and
   `resolve-branch-sha` returns nil for any failure, so the first
   `git worktree add` started after the cancel. `create-empty-worktree`
   now checks the flag before its first add: an interrupt there returns
   `:exec-interrupted` with the catalog text
   `:worktree/base-interrupted`, the flag kept, and no add or removal
   started, as for an interrupt while waiting for the lock.
2. The deadline is not strict (thread 5055706704). See Known limits:
   one timed git call can end up to about 2 s past the deadline while
   `worktree-lock` is held. These waits are the shared runner's policy.
   A follow-up PR, `fix/worktree-provision-strict-deadline`, gives
   provisioning's git calls a strict drain and stop policy; it does not
   fit this PR's budget.
3. Tracing item 2 found a gap in this PR: `submodules/initialize!` ran
   `submodule status` right after `submodule update`, with no deadline
   check between them, so an update that ended at the deadline was
   followed by a status that started past it. `initialize!` now takes the
   deadline. Past it after the update, no status runs, and
   `create-worktree` removes the worktree and returns `:timeout`
   (`by-deadline`), as after its other steps.

This was split from PR #3328 so that PR stays within its budget. This is the lower stratum, the dag-executor, and it stands
alone. PR #3328 already passes `:deadline-ms` for governed runs.

## Changes in Detail

| File | Change |
|------|--------|
| `worktree/deadline.clj` (new) | `ms-left`, `past?`, `passed` (the `:timeout` error, with an optional `:cause`), `timeout-ms` (the time left, at least 1 ms, because the process runner reads 0 as no bound), `add-git` (a `git worktree add` bounded by it), `submodule-timeout-ms` (the configured timeout cut to it), and `lock-by!` (`lock`, or `tryLock` with the time left). |
| `worktree.clj` | `resolve-branch-sha` takes a timeout, nil for none. |
| `worktree/provision.clj` | `worktree-lock` is a `ReentrantLock`. `create-worktree` takes a fifth argument, `deadline-ms`, and is the only place that takes the lock. It unlocks in a `finally` on the same thread, once per lock taken. `create-empty-worktree` no longer takes the lock itself. It is private, and `create-worktree`, its only caller, holds the lock while it runs. Its three `git worktree add` calls (`add-attempts`) go through `add-git`, and it resolves the base within the time left. The cleanup after a failed add (`remove-attempt!`) runs `git worktree unlock` on the path before `worktree prune`, ignoring its exit, which is non-zero when nothing is locked. It also runs when the deadline ends provisioning after an add has started. New `by-deadline` checks the deadline after the worktree is made and after the submodules. |
| `worktree/submodules.clj` | `initialize!` takes the deadline, and runs no `submodule status` once it has passed after the checkout. |
| `worktree/executor.clj` | `acquire-environment!` passes env-config's `:deadline-ms` to `create-worktree`. |
| `config/dag-executor/runtime/messages/en-US.edn` | `:worktree/deadline-passed`, `:worktree/lock-interrupted`, `:worktree/base-interrupted`. |
| `worktree_test.clj` | The existing `create-worktree` calls pass `nil` for the new argument. Eight new tests, listed below. |
| `projects/miniforge/test/.../dag_executor/worktree_locked_entry_test.clj` (new) | A locked entry whose directory is gone is recovered by the next `create-worktree`. A project test: it runs real git and takes over 100 ms. |

Why only one site takes the lock: a monitor and a `ReentrantLock` do
not exclude each other, so the two sites had to change together. The
inner site was a reentrant second hold of the same lock, taken while
the outer one was held, so removing it changes nothing.

`deadline.clj` is a separate namespace so that `provision.clj` stays
within three layers. With the helpers inside it, it had five.

### Known limits

Each timed git call (`run-runtime-timed`, `oci_cli/process.clj`) ends
by one of two paths, never both, and neither stops exactly at the
deadline:

1. Git exits before the deadline while a child keeps its stdout or
   stderr open. `settle-drains!` (`runtime/process.clj`) reads until the
   later of the deadline and 1 s after the exit: up to 1 s past.
2. Git is still running at the deadline. `destroy-process-tree!` sends
   SIGTERM to the tree, children first, waits up to 1 s for git, then
   sends SIGKILL and waits up to 1 s more (`process_shutdown/stop!`): up
   to 2 s past, for a checkout that ignores SIGTERM.

Provisioning checks the deadline before the base's rev-parse, before
each add, before the submodules, between their checkout and its
verification, and after them, so only one call overruns: about 2 s at
most. `worktree-lock` is held for that time before the cleanup starts,
and the cleanup after a killed add is not bounded (case 2 below). What a killed add leaves depends on whether git cleans
up after its killed child before the kill reaches it. These
cases were run against this branch's code, in a temporary repository
with git 2.54.0. The checkout was made slow with a smudge filter that
sleeps 6 s, and each deadline was 1.5 s ahead. Cases 1, 2 and 4 ran
before the unlock below was added to the cleanup; case 3 ran before and
after.

1. The kill alone (`add-git` called on its own). The add exited 124.
   Only the new branch was left: git had removed the new worktree's
   directory and its `.git/worktrees/<name>` entry itself. The next
   `create-worktree` with the same name, without a deadline, succeeded.
2. The kill inside `create-worktree`. It returned `:timeout` after
   1.6 s. The cleanup that follows a failed add (`rm -rf`,
   `worktree prune`, `branch -D`, all unbounded) then deleted the
   branch, and nothing was left. The next `create-worktree` with the
   same name succeeded.
3. Git killed before it cleans up. This was produced by killing only
   the `git worktree add` process, so its checkout child ran to its
   end. Left behind: the worktree directory, the branch, and the
   `.git/worktrees/<name>` entry with git's `locked` file. Before the
   unlock was added to the cleanup, the next `create-worktree` with the
   same name was not recovered. Prune skipped the locked entry, the
   branch stayed, and the last add, the detached one, failed with git's
   "is a missing but locked worktree", so the result was
   `:worktree-create-failed`. With the unlock, the same case recovers:
   the next `create-worktree` succeeded, its worktree is on the task
   branch, and the new entry has no `locked` file.
   `worktree-locked-entry-test` checks this without timing. Main never
   kills an add, so without the unlock this PR would have added the
   failure.
4. A stale `refs/heads/<name>.lock`, made by hand, not by a kill. The
   next `create-worktree` succeeded, but on the detached-HEAD fallback,
   with no branch made, and the lock file stayed.

A task's worktree name is `task-` and the first 8 characters of its
task id, so a later attempt of the same task reuses the name. No
`index.lock` was left in any of these cases.

## Testing Plan

Run with a temporary `MINIFORGE_HOME`:

1. New tests in `worktree_test.clj`:
   1. A deadline that has passed returns `:timeout` and runs no git
      command.
   2. Another thread holds the lock. A deadline 50 ms ahead ends the
      wait with `:timeout` within a second, and no git command runs.
   3. Two worktrees are created at once, one with a deadline and one
      without. The first one's add blocks until the second is waiting
      on the lock, then the add events come in order: the first add
      starts and ends before the second starts. No sleep.
   4. A thread that already holds the lock can still create a worktree
      with a deadline, and afterwards holds the lock exactly once.
   5. With a deadline 60 s ahead, the base's `git rev-parse`,
      `git worktree add` and the submodule update get a timeout of at
      most 60 s, not the configured 120 s.
   6. `acquire-environment!` passes env-config's `:deadline-ms` on.
   7. A deadline that passes at each step, with the deadline check
      stubbed so that it passes during a chosen git command: once the
      lock is taken (no git runs), during the rev-parse (no add, nothing
      removed), during the retry or the detached add (what it left is
      removed, and no later add runs), during an add that succeeds (no
      submodule starts, and the worktree is removed), during submodules
      that succeed (the worktree is removed), and during submodules it
      cuts short (`:timeout`, with `:worktree-submodule-init-failed` as
      its cause). Each returns `:timeout` with the catalog text. After a
      failed add, the timeout's `:cause` is that add's
      `:worktree-create-failed`; past the deadline during the rev-parse
      there is no cause.
   8. An add that the timed runner reports interrupted: the
      InterruptedException is thrown with the flag set, no second add
      starts, and the removal runs with the flag clear.
   9. A rev-parse of the base that the timed runner reports interrupted:
      `:exec-interrupted` with the catalog text, the flag kept, and no
      add or removal run.
   10. A submodule update that succeeds as the deadline passes: no
       `submodule status` runs, the worktree is removed, and the result
       is `:timeout`.
2. New project test `worktree-locked-entry-test`, on a real repository.
   It makes the task's worktree, locks it with `git worktree lock`, and
   deletes its directory, as an add killed before git's cleanup leaves
   it. The next `create-worktree` must succeed on the `-b` path, with
   the worktree on the task branch, and leave no `locked` file.
3. Every dag-executor test namespace that touches worktrees, 17 of them.
4. Mutants. Each replaces one function, and each must be caught:
   1. `lock-by!` that waits with no deadline.
   2. `add-git` that ignores the deadline.
   3. `submodule-timeout-ms` that ignores it.
   4. `past?` that is never true.
   5. `timeout-ms` that returns nil, so nothing is bounded.
   6. `by-deadline` that returns its result unchanged.
   7. `by-deadline` that returns `:timeout` but keeps the worktree.
5. Source mutants, each an edit to the source that is then restored:
   1. `create-worktree` back on a monitor (`locking`) while another
      worktree holds the lock: a one-site conversion.
   2. The untimed path taking no lock, and unlocking only a lock it
      holds.
   3. The executor passing `nil` for the deadline.
   4. The cleanup without the unlock.
   5. No removal when the deadline ends an add.
   6. The base's rev-parse without a timeout.
   7. The base resolved even past the deadline.
   8. An interrupted add treated as a failed one, and retried.
   9. The interrupted add's removal run with the flag still set.
   10. The timeout without the failed add as its cause.
   11. No check of the interrupt flag after the base's rev-parse.
   12. No deadline check between the submodule update and its status.
6. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.

Results: the 17 namespaces and the project test ran 267 tests and 996
assertions, with 0 failures and 0 errors. All four mutants were caught. Three failed
assertions; `add-git` failed with an error, because the bounds test
found no timeout to compare. The source mutants were caught as follows:

1. The monitor conversion failed 3 assertions, in the passed-deadline
   test and the lock-wait test. A monitor does not exclude a holder of
   the `ReentrantLock`, so git ran.
2. The untimed path without the lock failed the serialization test.
3. The executor passing `nil` failed the deadline test for
   `acquire-environment!`.
4. The cleanup without the unlock failed the project test: 2 failed
   assertions and 1 error.

The lock-wait test takes 60 ms and the serialization test 59 ms. The
other new component tests take under 1 ms. The project test took
560 ms.

After the review fixes (item 1.3 rewritten, items 1.5 and 1.7, mutants
5 to 7 and source mutants 5 to 7 added): the 17 namespaces and the
project test ran 268 tests and 1015 assertions, with 0 failures and 0
errors. All eight var mutants were caught: the seven above (1, 1, 1, 2,
2, 7 and 4 failed assertions or errors, in that order) and the untimed
path taking no lock (3 failures, 12 errors). The source mutants were
caught as follows:

1. No removal when the deadline ends an add: 2 failed assertions.
2. The base's rev-parse without a timeout: 1 error, in the bounds test.
3. The base resolved past the deadline: 1 failed assertion.

The serialization test now takes 3 ms, the lock-wait test 60 ms, and
the new deadline test 3 ms. The project test took 574 ms.

After the second review's fixes (items 7 and 8, source mutants 8 to
10): the 17 namespaces and the project test ran 269 tests and 1021
assertions, with 0 failures and 0 errors. All eight var mutants were
caught again. The three new source mutants were caught: the
interrupted add retried, 4 failed assertions; its removal run with the
flag set, 1; the timeout without the failed add as its cause, 1. The
new interrupted-add test takes 4 ms and the lock-wait test 57 ms. The
project test took 908 ms.

After the third review's fix (the interrupted rev-parse): `worktree-test`
ran 47 tests and 142 assertions, with 0 failures and 0 errors. The new
test, `test-an-interrupted-base-lookup-ends-provisioning-before-any-add`,
takes under 1 ms. A source mutant without the flag check failed 3
assertions. The other namespaces do not reach this check and were not
rerun.

After the submodule fix (review item 3): `worktree-test`,
`worktree-lifecycle-test`, `worktree-detached-persist-test`,
`host-guarded-test` and the project test `worktree-locked-entry-test`
ran 75 tests and 221 assertions, with 0 failures and 0 errors. The new
test, `test-a-submodule-checkout-that-ends-at-the-deadline-runs-no-status`,
takes 1 ms. Source mutant 12 failed it, 1 assertion. The project test
took 1131 ms.

## Deployment Plan

None. Behaviour changes only for an env-config that carries
`:deadline-ms`. PR #3328 adds the first caller. The two PRs merge in
either order.

## Related Issues/PRs

1. PR #3328 (`fix/governed-pipeline-timeout`): the governed run's
   deadline, and the env-config `:deadline-ms` this PR reads. Its
   thread 5054056496 reported the gap.
2. PR #3332 (`fix/oci-capsule-time-limit`): the OCI capsule stops by the
   same deadline.
3. N11 §2.2 (Capsule Boundaries, Time).

## Checklist

- [x] Apache 2.0 header on the new source
- [x] Timeout reported as data: the `:timeout` error code and catalog
      text
- [x] `bb lint:stratum-files` passes without warn mode
- [x] clj-kondo clean on changed files
- [x] New tests each take under 100 ms
- [x] Behaviour without `:deadline-ms` unchanged
